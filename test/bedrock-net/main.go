// Command netpeer checks a NetherNet echo server with go-nethernet, the client side of which is built on pion.
package main

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"encoding/binary"
	"errors"
	"flag"
	"fmt"
	"io"
	"log/slog"
	mrand "math/rand/v2"
	"net"
	"net/http"
	"os"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/df-mc/go-nethernet"
	"github.com/df-mc/go-nethernet/endpoint"
	"github.com/pion/webrtc/v5"
)

var (
	server  = flag.String("server", "", "address of the echo server")
	pid     = flag.Int("pid", 0, "process whose CPU time is reported")
	conns   = flag.Int("conns", 1, "connections at once")
	mode    = flag.String("mode", "sizes", "sizes, burst, close, idle or busy")
	seconds = flag.Int("seconds", 10, "how long idle and busy last")
	size    = flag.Int("size", 1024, "bytes per message when busy")
	rate    = flag.Int("rate", 0, "messages per second and connection when busy, 0 for as many as possible")
	window  = flag.Int("window", 16, "messages under way per connection when busy without a rate")
	loss    = flag.Float64("loss", 0, "share of datagrams a proxy drops; it also repeats 2% and delays 10% by up to 20 ms")
	record  = flag.String("record", "", "file for the offer and every datagram of a short session")
	tape    strings.Builder
)

func main() {
	flag.Parse()
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, "FAIL:", err)
		os.Exit(1)
	}
}

func run() error {
	client := http.DefaultClient
	if *loss > 0 || *record != "" {
		p, err := listenProxy(*server)
		if err != nil {
			return err
		}
		_, serverPort, _ := net.SplitHostPort(*server)
		client = &http.Client{Transport: rewrite{serverPort, strconv.Itoa(p.LocalAddr().(*net.UDPAddr).Port)}}
	}

	if *record != "" {
		return recordSession(client)
	}

	start := time.Now()
	all := make([]*nethernet.Conn, *conns)
	if err := each(func(i int) (err error) { all[i], err = dial(client); return err }); err != nil {
		return err
	}
	fmt.Printf("%d connected in %v\n", *conns, time.Since(start).Round(time.Millisecond))
	defer each(func(i int) error { return all[i].Close() })

	cpu, start := cpuTime(), time.Now()
	var moved int64
	var err error
	switch *mode {
	case "sizes":
		err = each(func(i int) error { return sizes(all[i], uint64(i)) })
	case "burst":
		times := make([]time.Duration, *conns)
		err = each(func(i int) error {
			start := time.Now()
			defer func() { times[i] = time.Since(start) }()
			return burst(all[i], "burst")
		})
		slices.Sort(times)
		fmt.Printf("200 KB arrived after %v (median), %v (slowest)\n", times[len(times)/2], times[len(times)-1])
	case "close":
		return each(func(i int) error { return closed(all[i]) })
	case "idle":
		time.Sleep(time.Duration(*seconds) * time.Second)
	case "busy":
		counts := make([]int64, *conns)
		err = each(func(i int) (err error) { counts[i], err = busy(all[i], uint64(i)); return err })
		for _, n := range counts {
			moved += n
		}
	}
	if err != nil {
		return err
	}
	took := time.Since(start).Seconds()
	fmt.Printf("ok: %s took %.2f s, server CPU %.2f%% of a core", *mode, took, (cpuTime()-cpu)/took*100)
	if moved > 0 {
		fmt.Printf(", %.1f MB/s each way, %.0f messages/s each way", float64(moved)/took/1e6, float64(moved)/took/float64(*size))
	}
	fmt.Println()
	// Whatever happened before, every connection still has to work.
	return each(func(i int) error { return echo(all[i], message(uint64(i), 99, 5000)) })
}

// recordSession writes what the server gets to see in one session, for the tests in bedrock/net.
func recordSession(client *http.Client) error {
	c, err := dial(client)
	if err != nil {
		return err
	}
	for i, n := range []int{10, 3000} {
		if err := echo(c, message(0, uint64(i), n)); err != nil {
			return err
		}
	}
	if err := c.Close(); err != nil {
		return err
	}
	time.Sleep(100 * time.Millisecond)
	return os.WriteFile(*record, []byte(tape.String()), 0o644)
}

func each(f func(i int) error) error {
	errs := make([]error, *conns)
	var wg sync.WaitGroup
	for i := range errs {
		wg.Go(func() { errs[i] = f(i) })
	}
	wg.Wait()
	for i, err := range errs {
		if err != nil {
			return fmt.Errorf("connection %d: %w", i, err)
		}
	}
	return nil
}

func dial(client *http.Client) (*nethernet.Conn, error) {
	key, err := ecdsa.GenerateKey(elliptic.P384(), rand.Reader)
	if err != nil {
		return nil, err
	}
	identity, err := nethernet.SelfSignedIdentity(key, "self")
	if err != nil {
		return nil, err
	}
	engine := nethernet.NewSettingEngine()
	engine.SetIncludeLoopbackCandidate(true)
	d := nethernet.Dialer{Identity: identity, Log: slog.New(slog.DiscardHandler), API: webrtc.NewAPI(webrtc.WithSettingEngine(engine))}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	return d.DialContext(ctx, "http://"+*server, endpoint.ClientConfig{HTTPClient: client}.New())
}

// message returns bytes that differ for every connection and number.
func message(conn, number uint64, size int) []byte {
	var seed [32]byte
	binary.LittleEndian.PutUint64(seed[:], conn)
	binary.LittleEndian.PutUint64(seed[8:], number)
	b := make([]byte, size)
	_, _ = mrand.NewChaCha8(seed).Read(b)
	return b
}

func receive(c *nethernet.Conn, want []byte) error {
	got, err := c.ReadPacket()
	if err != nil {
		return fmt.Errorf("receive: %w", err)
	}
	if !bytes.Equal(got, want) {
		return fmt.Errorf("got %d other bytes instead of the expected %d", len(got), len(want))
	}
	return nil
}

func echo(c *nethernet.Conn, b []byte) error {
	if _, err := c.Write(b); err != nil {
		return fmt.Errorf("send: %w", err)
	}
	return receive(c, b)
}

// sizes sends messages of many sizes without waiting and expects all of them back in order.
func sizes(c *nethernet.Conn, conn uint64) error {
	var all [][]byte
	for _, n := range []int{1, 2, 3, 100, 1130, 1131, 1132, 1133, 4096, 65535, 200000, 262142, 262143, 262144, 1 << 20, 1} {
		all = append(all, message(conn, uint64(len(all)), n))
	}
	for i := range 200 {
		all = append(all, message(conn, uint64(len(all)), 1+i*7))
	}
	sent := make(chan error, 1)
	go func() {
		for _, b := range all {
			if _, err := c.Write(b); err != nil {
				sent <- fmt.Errorf("send: %w", err)
				return
			}
		}
		sent <- nil
	}()
	for i, b := range all {
		if err := receive(c, b); err != nil {
			return fmt.Errorf("message %d: %w", i, err)
		}
	}
	return <-sent
}

// burst asks for what a server sends when someone joins.
func burst(c *nethernet.Conn, request string) error {
	if _, err := c.Write([]byte(request)); err != nil {
		return err
	}
	for n := range 50 {
		if err := receive(c, bytes.Repeat([]byte{byte(n)}, 4096)); err != nil {
			return fmt.Errorf("message %d: %w", n, err)
		}
	}
	return nil
}

// closed checks the unreliable channel, and that everything sent before the server closes still arrives.
func closed(c *nethernet.Conn) error {
	b := message(1, 2, 900)
	if _, err := c.Send(b, nethernet.MessageReliabilityUnreliable); err != nil {
		return err
	}
	if err := receive(c, b); err != nil {
		return err
	}
	if err := burst(c, "close"); err != nil {
		return err
	}
	start := time.Now()
	select {
	case <-c.Context().Done():
		fmt.Printf("closed %v after the last message: %v\n", time.Since(start).Round(time.Millisecond), context.Cause(c.Context()))
		return nil
	case <-time.After(5 * time.Second):
		return errors.New("still open")
	}
}

func busy(c *nethernet.Conn, conn uint64) (int64, error) {
	end := time.Now().Add(time.Duration(*seconds) * time.Second)
	b := message(conn, 0, *size)
	slots := make(chan struct{}, 4096)
	if *rate == 0 {
		slots = make(chan struct{}, *window)
	}
	sent := make(chan error, 1)
	go func() {
		defer close(slots)
		for time.Now().Before(end) {
			slots <- struct{}{}
			if _, err := c.Write(b); err != nil {
				sent <- err
				return
			}
			if *rate > 0 {
				time.Sleep(time.Second / time.Duration(*rate))
			}
		}
		sent <- nil
	}()
	var n int64
	for range slots {
		if err := receive(c, b); err != nil {
			return n, err
		}
		n += int64(len(b))
	}
	return n, <-sent
}

func cpuTime() float64 {
	b, _ := os.ReadFile(fmt.Sprintf("/proc/%d/stat", *pid))
	f := strings.Fields(string(b[bytes.LastIndexByte(b, ')')+1:]))
	if len(f) < 13 {
		return 0
	}
	user, _ := strconv.ParseFloat(f[11], 64)
	system, _ := strconv.ParseFloat(f[12], 64)
	return (user + system) / 100
}

// rewrite points the server's answer at the proxy.
type rewrite struct{ from, to string }

func (r rewrite) RoundTrip(req *http.Request) (*http.Response, error) {
	if *record != "" {
		b, err := io.ReadAll(req.Body)
		if err != nil {
			return nil, err
		}
		req.Body = io.NopCloser(bytes.NewReader(b))
		// The server ignores where the client is, and the recording shouldn't tell.
		b = regexp.MustCompile(`(?m)^(a=candidate|c=).*\n`).ReplaceAll(b, nil)
		fmt.Fprintf(&tape, "offer %x", fmt.Sprintf("POST %s HTTP/1.1\r\nHost: %s\r\nContent-Length: %d\r\n\r\n%s", req.URL.Path, req.Host, len(b), b))
		tape.WriteByte('\n')
	}
	resp, err := http.DefaultTransport.RoundTrip(req)
	if err != nil {
		return nil, err
	}
	b, err := io.ReadAll(resp.Body)
	resp.Body.Close()
	b = bytes.ReplaceAll(b, []byte(" "+r.from+" "), []byte(" "+r.to+" "))
	resp.Body, resp.ContentLength = io.NopCloser(bytes.NewReader(b)), int64(len(b))
	return resp, err
}

// listenProxy forwards datagrams both ways, badly.
func listenProxy(to string) (net.PacketConn, error) {
	front, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	go func() {
		links := map[string]net.Conn{}
		b := make([]byte, 2048)
		for {
			n, from, err := front.ReadFrom(b)
			if err != nil {
				return
			}
			back := links[from.String()]
			if back == nil {
				if back, err = net.Dial("udp", to); err != nil {
					return
				}
				links[from.String()] = back
				go func() {
					b := make([]byte, 2048)
					for {
						n, err := back.Read(b)
						if err != nil {
							return
						}
						mangle(b[:n], func(b []byte) { _, _ = front.WriteTo(b, from) })
					}
				}()
			}
			if *record != "" {
				fmt.Fprintf(&tape, "%s %x\n", back.LocalAddr(), b[:n])
			}
			mangle(b[:n], func(b []byte) { _, _ = back.Write(b) })
		}
	}()
	return front, nil
}

func mangle(b []byte, send func([]byte)) {
	if *record != "" {
		send(b)
		return
	}
	if mrand.Float64() < *loss {
		return
	}
	if mrand.Float64() < 0.02 {
		send(b)
	}
	if mrand.Float64() < 0.1 {
		b = bytes.Clone(b)
		time.AfterFunc(time.Duration(mrand.IntN(20000))*time.Microsecond, func() { send(b) })
		return
	}
	send(b)
}
