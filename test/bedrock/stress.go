package main

import (
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	cryptorand "crypto/rand"
	"encoding/binary"
	"fmt"
	"io"
	"math"
	"math/rand"
	"net"
	"net/http"
	"sync"
	"sync/atomic"
	"time"

	"github.com/go-gl/mathgl/mgl32"
	"github.com/google/uuid"
	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/protocol"
	"github.com/sandertv/gophertunnel/minecraft/protocol/login"
	"github.com/sandertv/gophertunnel/minecraft/protocol/packet"
)

// wire is NetherNet that keeps the raw connection within reach and counts or records what passes.
type wire struct {
	minecraft.NetherNet
	conn     net.Conn
	received *atomic.Int64
	sent     func(message []byte)
}

type wireConn struct {
	net.Conn
	w *wire
}

func (w *wire) DialContextIdentity(ctx context.Context, address, token string, key *ecdsa.PrivateKey) (net.Conn, error) {
	conn, err := w.NetherNet.DialContextIdentity(ctx, address, token, key)
	if err != nil {
		return nil, err
	}
	w.conn = conn
	return wireConn{conn, w}, nil
}

func (c wireConn) Write(b []byte) (int, error) {
	if c.w.sent != nil {
		c.w.sent(b)
	}
	return c.Conn.Write(b)
}

func (c wireConn) Read(b []byte) (int, error) {
	n, err := c.Conn.Read(b)
	c.w.count(n)
	return n, err
}

// ReadPacket is what gophertunnel reads with if the transport has it, since NetherNet keeps messages apart.
func (c wireConn) ReadPacket() ([]byte, error) {
	b, err := c.Conn.(interface{ ReadPacket() ([]byte, error) }).ReadPacket()
	c.w.count(len(b))
	return b, err
}

func (w *wire) count(n int) {
	if w.received != nil {
		w.received.Add(int64(n))
	}
}

func (c wireConn) BatchHeader() []byte     { return nil }
func (c wireConn) DisableEncryption() bool { return true }

func (w *wire) join(address, name string) (*minecraft.Conn, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	return minecraft.Dialer{
		IdentityData:         login.IdentityData{DisplayName: name, Identity: uuid.NewMD5(uuid.NameSpaceOID, []byte(name)).String()},
		ClientData:           login.ClientData{DeviceOS: protocol.DeviceWin10, LanguageCode: "en_US"},
		DisablePortFollowing: true,
	}.DialContextNetwork(ctx, w, "http://"+address)
}

// load has this many players walk in circles around the spawn, each saying something every ten seconds.
func load(address string, players, seconds int) int {
	var received, playing atomic.Int64
	gate := make(chan struct{}, 16)
	for i := range players {
		go func() {
			gate <- struct{}{}
			conn, err := (&wire{received: &received}).join(address, fmt.Sprint("Load ", i))
			<-gate
			if err != nil {
				emit("error", fields{"message": err.Error()})
				return
			}
			playing.Add(1)
			defer playing.Add(-1)
			go func() {
				for tick := uint64(i); ; tick++ {
					sin, cos := math.Sincos(float64(tick) * 0.02)
					at := mgl32.Vec3{float32(cos * 10), 1 + eyeHeight, float32(sin * 10)}
					if conn.WritePacket(&packet.PlayerAuthInput{Position: at, Yaw: float32(tick % 360), Tick: tick, InputData: protocol.NewInputFlags(packet.InputFlagCount)}) != nil {
						return
					}
					if tick%200 == 0 {
						_ = conn.WritePacket(&packet.Text{TextType: packet.TextTypeChat, SourceName: "Load", Message: fmt.Sprint("hello from ", i)})
					}
					time.Sleep(time.Second / 20)
				}
			}()
			for err == nil {
				_, err = conn.ReadBytes()
			}
			emit("ended", fields{"name": fmt.Sprint("Load ", i), "message": err.Error()})
		}()
	}
	for start := time.Now(); playing.Load() < int64(players) && time.Since(start) < 60*time.Second; {
		time.Sleep(100 * time.Millisecond)
	}
	time.Sleep(3 * time.Second)
	before := received.Load()
	time.Sleep(time.Duration(seconds) * time.Second)
	stayed := playing.Load()
	emit("load", fields{"players": players, "playing": stayed, "bytesPerSecond": (received.Load() - before) / int64(seconds)})
	if stayed != int64(players) {
		return 1
	}
	return 0
}

// fuzz sends random and damaged messages before and after the login, offers that aren't, and stray datagrams.
func fuzz(address string, seconds, seed int) int {
	var mu sync.Mutex
	var before, after [][]byte // What real logins sent, and what any client may send.
	record := func(b []byte) {
		mu.Lock()
		defer mu.Unlock()
		if len(before) < 200 {
			before = append(before, bytes.Clone(b))
		}
	}
	first, err := (&wire{sent: record}).join(address, "Sample")
	if err != nil {
		emit("error", fields{"message": err.Error()})
		return 1
	}
	_ = first.Close()
	for id, create := range packet.NewClientPool() {
		func() {
			defer func() { _ = recover() }() // Some can't be written empty.
			out := &bytes.Buffer{}
			_ = (&packet.Header{PacketID: id}).Write(out)
			create().Marshal(protocol.NewWriter(out, 0))
			after = append(after, out.Bytes())
		}()
	}

	var connections, messages, played, offers atomic.Int64
	end := time.Now().Add(time.Duration(seconds) * time.Second)
	var all sync.WaitGroup
	for n := range 12 {
		all.Go(func() {
			random := rand.New(rand.NewSource(int64(seed*1000 + n)))
			for round := 0; time.Now().Before(end); round++ {
				w := &wire{}
				if random.Intn(3) == 0 {
					key, _ := ecdsa.GenerateKey(elliptic.P384(), cryptorand.Reader)
					ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
					_, err := w.DialContextIdentity(ctx, "http://"+address, "", key)
					cancel()
					if err != nil {
						continue
					}
				} else {
					conn, err := w.join(address, fmt.Sprintf("F%d %d", n, round))
					if err != nil {
						continue
					}
					played.Add(1)
					go func() {
						for err == nil {
							_, err = conn.ReadBytes()
						}
					}()
				}
				connections.Add(1)
				for range random.Intn(400) {
					mu.Lock()
					message := damaged(random, before, after)
					mu.Unlock()
					if _, err := w.conn.Write(message); err != nil {
						break
					}
					messages.Add(1)
					if random.Intn(30) == 0 {
						time.Sleep(time.Duration(random.Intn(60)) * time.Millisecond)
					}
				}
				_ = w.conn.Close()
			}
		})
	}
	all.Go(func() {
		random := rand.New(rand.NewSource(int64(seed)))
		udp, err := net.Dial("udp", address)
		if err != nil {
			return
		}
		defer udp.Close()
		for time.Now().Before(end) {
			// STUN, DTLS and SCTP all start with a kind and a length.
			kinds := [][]byte{{0, 1, 0, 8, 0x21, 0x12, 0xa4, 0x42}, {22, 254, 253, 0, 0}, {23, 254, 253, 0, 1}, {20, 254, 253, 0, 0}, {}}
			_, _ = udp.Write(append(kinds[random.Intn(len(kinds))], noise(random, 1400)...))
			if random.Intn(40) == 0 {
				offer := noise(random, 2000)
				if random.Intn(2) == 0 {
					offer = fmt.Appendf(nil, "CONNECTREQUEST %d v=0\r\na=ice-ufrag:%x\r\na=candidate:%d 1 udp 1 127.0.0.1 %d typ host\r\na=identity:%x\r\n", random.Uint64(), noise(random, 9), random.Int(), random.Intn(70000), noise(random, 50))
				}
				if answer, err := http.Post("http://"+address+[]string{"/", "/v1/join", "/v1/join/1"}[random.Intn(3)], "text/plain", bytes.NewReader(offer)); err == nil {
					_, _ = io.Copy(io.Discard, answer.Body)
					_ = answer.Body.Close()
				}
				if tcp, err := net.Dial("tcp", address); err == nil {
					_, _ = tcp.Write(noise(random, 3000))
					_ = tcp.Close()
				}
				offers.Add(2)
			}
			time.Sleep(time.Millisecond)
		}
	})
	all.Wait()
	emit("fuzzed", fields{"connections": connections.Load(), "messages": messages.Load(), "played": played.Load(), "offers": offers.Load()})
	last, err := (&wire{}).join(address, "Last")
	if err != nil {
		emit("error", fields{"message": "nobody can join anymore: " + err.Error()})
		return 1
	}
	_ = last.Close()
	return 0
}

func noise(random *rand.Rand, most int) []byte {
	b := make([]byte, random.Intn(most))
	_, _ = random.Read(b)
	return b
}

func damaged(random *rand.Rand, before, after [][]byte) []byte {
	extremes := [][]byte{{255, 255, 255, 255, 15}, {255, 255, 255, 255, 7}, {0, 0, 192, 127}, {0, 0, 128, 127}, {255, 255, 127, 127}, {255, 255, 255, 255, 255, 255, 255, 255}, {0}, {255, 255, 255, 127}}
	hurt := func(b []byte) []byte {
		b = bytes.Clone(b)
		if len(b) < 2 {
			return b
		}
		switch at := 1 + random.Intn(len(b)-1); random.Intn(5) {
		case 0:
			return b[:at]
		case 1:
			b[at] ^= 1 << random.Intn(8)
		case 2, 3:
			return append(b[:at], append(bytes.Clone(extremes[random.Intn(len(extremes))]), noise(random, 40)...)...)
		}
		return b
	}
	if random.Intn(5) == 0 {
		return hurt(before[random.Intn(len(before))])
	}
	if random.Intn(40) == 0 {
		return append([]byte{byte(random.Intn(3))}, noise(random, 3000)...)
	}
	// A batch that isn't compressed.
	batch := []byte{255}
	for range 1 + random.Intn(4) {
		p := hurt(after[random.Intn(len(after))])
		batch = append(binary.AppendUvarint(batch, uint64(len(p))), p...)
	}
	return batch
}
