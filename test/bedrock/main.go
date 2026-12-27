// Command bedrockpeer is an independent Bedrock Edition peer for testing the server. It relies on gophertunnel
// for the protocol and on dragonfly for the vanilla block palette, and shares no code with the server.
package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/hex"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"reflect"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/sandertv/go-raknet"
	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/protocol"
	"github.com/sandertv/gophertunnel/minecraft/protocol/packet"
)

const usage = `usage:
  bot    [-net raknet|nethernet] [-radius n] [-record file] [-issuer url [-bad expired|stranger|audience|stolen]] host:port name
  issuer host:port   (a stand-in for the account service, until stdin ends)
  load   host:port players seconds
  fuzz   host:port seconds seed
  ping   [-net raknet|nethernet] host:port
  decode [-client] [-v]   (hex packets on stdin, one per line)`

func main() {
	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, usage)
		os.Exit(64)
	}
	flags := flag.NewFlagSet(os.Args[1], flag.ExitOnError)
	network := flags.String("net", "raknet", "transport: raknet or nethernet")
	radius := flags.Int("radius", 8, "chunk radius to request")
	record := flags.String("record", "", "file that gets every packet received, as input for decode")
	issuer := flags.String("issuer", "", "account service that signs the login")
	bad := flags.String("bad", "", "what is wrong with the account's token")
	client := flags.Bool("client", false, "decode packets sent by a client instead of a server")
	verbose := flags.Bool("v", false, "print the decoded fields")
	_ = flags.Parse(os.Args[2:])
	args := flags.Args()

	switch {
	case os.Args[1] == "bot" && len(args) == 2:
		os.Exit(runBot(*network, args[0], args[1], int32(*radius), *record, *issuer, *bad))
	case os.Args[1] == "issuer" && len(args) == 1:
		os.Exit(serveAccounts(args[0]))
	case os.Args[1] == "load" && len(args) == 3:
		os.Exit(load(args[0], number(args[1]), number(args[2])))
	case os.Args[1] == "fuzz" && len(args) == 3:
		os.Exit(fuzz(args[0], number(args[1]), number(args[2])))
	case os.Args[1] == "ping" && len(args) == 1:
		os.Exit(ping(*network, args[0]))
	case os.Args[1] == "decode" && len(args) == 0:
		os.Exit(decodeLines(*client, *verbose))
	}
	fmt.Fprintln(os.Stderr, usage)
	os.Exit(64)
}

func number(text string) int {
	n, err := strconv.Atoi(text)
	if err != nil {
		fmt.Fprintln(os.Stderr, usage)
		os.Exit(64)
	}
	return n
}

type fields = map[string]any

var stdout sync.Mutex

// emit prints one event as a line of JSON.
func emit(event string, f fields) {
	if f == nil {
		f = fields{}
	}
	f["event"] = event
	line, err := json.Marshal(f)
	if err != nil {
		line, _ = json.Marshal(fields{"event": "warning", "message": fmt.Sprintf("cannot print %s event: %v", event, err)})
	}
	stdout.Lock()
	defer stdout.Unlock()
	fmt.Println(string(line))
}

func ping(network, address string) int {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	var pong []byte
	var err error
	if network == "nethernet" {
		pong, err = minecraft.NetherNet{}.PingContext(ctx, "http://"+address)
	} else {
		pong, err = raknet.PingContext(ctx, address)
	}
	if err != nil {
		emit("error", fields{"message": err.Error()})
		return 1
	}
	answer := fields{"raw": string(pong)}
	names := []string{"edition", "name", "protocol", "version", "players", "maxPlayers", "serverId", "level", "gameMode", "gameModeId", "portV4", "portV6"}
	for i, value := range strings.Split(string(pong), ";") {
		if i < len(names) {
			answer[names[i]] = value
		}
	}
	emit("pong", answer)
	return 0
}

// decode reads one packet and fails if the packet is unknown, malformed, or longer or shorter than its fields.
func decode(pool packet.Pool, id uint32, payload []byte, shield *int32) (pk packet.Packet, err error) {
	create, ok := pool[id]
	if !ok {
		return nil, fmt.Errorf("unknown packet ID %d", id)
	}
	pk = create()
	defer func() {
		if r := recover(); r != nil {
			err = fmt.Errorf("%s: %v", nameOf(pk), r)
		}
	}()
	buf := bytes.NewBuffer(payload)
	pk.Marshal(protocol.NewReader(buf, *shield, false))
	if buf.Len() != 0 {
		return pk, fmt.Errorf("%s: %d bytes left over: %x", nameOf(pk), buf.Len(), buf.Bytes()[:min(buf.Len(), 64)])
	}
	// Shields are the only item with an extra field, so every later item depends on this ID.
	if registry, ok := pk.(*packet.ItemRegistry); ok {
		for _, item := range registry.Items {
			if item.Name == "minecraft:shield" {
				*shield = int32(item.RuntimeID)
			}
		}
	}
	return pk, nil
}

func nameOf(pk packet.Packet) string { return strings.TrimPrefix(fmt.Sprintf("%T", pk), "*packet.") }

func decodeLines(client, verbose bool) int {
	pool, status, shield := packet.NewServerPool(), 0, int32(0)
	if client {
		pool = packet.NewClientPool()
	}
	in := bufio.NewReader(os.Stdin)
	for n := 1; ; n++ {
		line, readErr := in.ReadString('\n')
		if line = strings.TrimSpace(line); line != "" {
			pk, result, err := roundTrip(pool, line, &shield)
			if err != nil {
				fmt.Printf("%d FAIL %v\n", n, err)
				status = 1
			} else {
				fmt.Printf("%d %s %s %d bytes\n", n, result, nameOf(pk), len(line)/2)
			}
			if verbose && pk != nil {
				fmt.Printf("  %+v\n", reflect.ValueOf(pk).Elem())
			}
		}
		if readErr != nil {
			return status
		}
	}
}

// roundTrip decodes a packet and compares its re-encoding. NBT compounds and entity metadata have no fixed order,
// so bytes that only moved are accepted as "reordered" if they decode to the same packet.
func roundTrip(pool packet.Pool, line string, shield *int32) (pk packet.Packet, result string, err error) {
	data, err := hex.DecodeString(line)
	if err != nil {
		return nil, "", err
	}
	buf, header := bytes.NewBuffer(data), packet.Header{}
	if err := header.Read(buf); err != nil {
		return nil, "", fmt.Errorf("header: %w", err)
	}
	if pk, err = decode(pool, header.PacketID, buf.Bytes(), shield); err != nil {
		return pk, "", err
	}
	out := &bytes.Buffer{}
	_ = header.Write(out)
	start := out.Len()
	pk.Marshal(protocol.NewWriter(out, *shield))
	if bytes.Equal(out.Bytes(), data) {
		return pk, "ok", nil
	}
	again, err := decode(pool, header.PacketID, out.Bytes()[start:], shield)
	if err != nil || out.Len() != len(data) || !reflect.DeepEqual(pk, again) {
		at := 0
		for at < min(out.Len(), len(data)) && out.Bytes()[at] == data[at] {
			at++
		}
		return pk, "", fmt.Errorf("%s: re-encoding differs from byte %d (%d bytes in, %d out)", nameOf(pk), at, len(data), out.Len())
	}
	return pk, "reordered", nil
}
