// Command reference runs a dragonfly server that is known to be good, to check the bot itself. It has no
// authentication, so it only listens on the loopback interface.
package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"log/slog"
	"net"
	"os"

	"github.com/df-mc/dragonfly/server"
	"github.com/df-mc/dragonfly/server/block"
	"github.com/df-mc/dragonfly/server/block/cube"
	"github.com/df-mc/dragonfly/server/cmd"
	"github.com/df-mc/dragonfly/server/entity"
	"github.com/df-mc/dragonfly/server/item"
	"github.com/df-mc/dragonfly/server/player"
	"github.com/df-mc/dragonfly/server/player/chat"
	"github.com/df-mc/dragonfly/server/player/form"
	"github.com/df-mc/dragonfly/server/session"
	"github.com/df-mc/dragonfly/server/world"
	"github.com/df-mc/dragonfly/server/world/chunk"
	"github.com/go-gl/mathgl/mgl64"
	"github.com/sandertv/go-raknet"
	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/protocol/packet"
)

func main() {
	port := flag.Int("port", 19140, "port on 127.0.0.1")
	network := flag.String("net", "raknet", "transport: raknet or nethernet")
	full := flag.Bool("full", false, "send whole chunk columns instead of answering sub chunk requests")
	creative := flag.Bool("creative", false, "start players in creative mode")
	flag.Parse()

	address := fmt.Sprintf("127.0.0.1:%d", *port)
	level := slog.LevelInfo
	if os.Getenv("DEBUG") != "" {
		level = slog.LevelDebug
	}
	conf := server.Config{
		Log: slog.New(slog.NewTextHandler(os.Stderr, &slog.HandlerOptions{Level: level})), Name: "Reference", AuthDisabled: true,
		MaxChunkRadius: 6, JoinMessage: chat.MessageJoin, QuitMessage: chat.MessageQuit, DisableResourceBuilding: true, RandomTickSpeed: -1,
		Listeners: []func(server.Config) (server.Listener, error){func(conf server.Config) (server.Listener, error) {
			var l server.Listener
			var err error
			if *network == "nethernet" {
				l, err = server.NetherNetConfig{Address: address}.Listener(conf)
			} else {
				l, err = server.ListenNetwork(conf, raknetNetwork{}, address)
			}
			return listener{l, *full}, err
		}},
	}
	srv := conf.New()
	srv.CloseOnProgramEnd()
	if *creative {
		srv.World().SetDefaultGameMode(world.GameModeCreative)
	}
	srv.World().SetSpawn(cube.Pos{0, -60, 0})
	srv.World().Do(showcase)
	cmd.Register(cmd.New("test", "Triggers what a bot has to handle", nil, action{}))
	srv.Listen()
	for p := range srv.Accept() {
		_ = p.Inventory().SetItem(0, item.NewStack(block.Planks{}, 64))
		_ = p.Inventory().SetItem(1, item.NewStack(item.Pickaxe{Tier: item.ToolTierIron}, 1))
	}
}

// showcase places a sample of all blocks dragonfly knows, so that chunks have large palettes and block entities.
func showcase(tx *world.Tx) {
	tx.SetBlock(showcasePos(0), block.NewChest(), &world.SetOpts{DisableBlockUpdates: true})
	n := 1
	for i, b := range world.DefaultBlockRegistry.Blocks() {
		_, liquid := b.(world.Liquid)
		_, entity := b.(world.NBTer) // The zero values of block entities crash dragonfly.
		if i%5 == 0 && !liquid && !entity {
			tx.SetBlock(showcasePos(n), b, &world.SetOpts{DisableBlockUpdates: true})
			n++
		}
	}
}

func showcasePos(n int) cube.Pos { return cube.Pos{16 + n%32, -40 + n/1024, 16 + n/32%32} }

type action struct {
	What string `cmd:"what"`
}

func (a action) Run(src cmd.Source, o *cmd.Output, tx *world.Tx) {
	p := src.(*player.Player)
	switch a.What {
	case "expect": // Prints the truth about the showcase, to be compared with what the bot decoded.
		for n := range 1200 {
			pos := showcasePos(n)
			name, states := tx.Block(pos).EncodeBlock()
			line, _ := json.Marshal(map[string]any{"x": pos[0], "y": pos[1], "z": pos[2], "name": name, "states": states})
			fmt.Println(string(line))
		}
	case "item":
		tx.AddEntity(entity.NewItem(world.EntitySpawnOpts{Position: p.Position().Add(mgl64.Vec3{3, 2, 3})}, item.NewStack(item.Diamond{}, 2)))
	case "form":
		p.SendForm(form.NewModal(answer{Yes: form.YesButton(), No: form.NoButton()}, "Question").WithBody("Well?"))
	case "teleport":
		p.Teleport(p.Position().Add(mgl64.Vec3{5, 0, 5}))
	case "kick":
		p.Disconnect("bye")
	default:
		o.Errorf("unknown test %s", a.What)
		return
	}
	o.Printf("did %s", a.What)
}

type answer struct{ Yes, No form.Button }

func (a answer) Submit(s form.Submitter, pressed form.Button, _ *world.Tx) {
	s.(*player.Player).Message("pressed ", pressed.Text)
}

// raknetNetwork exists because minecraft.RakNet cannot be used without going through its registry.
type raknetNetwork struct{}

func (raknetNetwork) DialContext(ctx context.Context, address string) (net.Conn, error) {
	return raknet.DialContext(ctx, address)
}
func (raknetNetwork) PingContext(ctx context.Context, address string) ([]byte, error) {
	return raknet.PingContext(ctx, address)
}
func (raknetNetwork) Listen(address string) (minecraft.NetworkListener, error) {
	return raknet.Listen(address)
}

type listener struct {
	server.Listener
	full bool
}

func (l listener) Accept() (session.Conn, error) {
	c, err := l.Listener.Accept()
	if err != nil || !l.full {
		return c, err
	}
	return &fullConn{Conn: c, flat: world.DefaultBlockRegistry}, nil
}

func (l listener) Disconnect(c session.Conn, reason string) error {
	if f, ok := c.(*fullConn); ok {
		c = f.Conn
	}
	return l.Listener.Disconnect(c, reason)
}

// fullConn replaces every chunk by a whole column that dragonfly encoded, since dragonfly itself only sends those
// to clients with a blob cache. All columns are equal: layer upon layer of different blocks.
type fullConn struct {
	session.Conn
	flat world.BlockRegistry
}

func (c *fullConn) WritePacket(pk packet.Packet) error {
	if p, ok := pk.(*packet.LevelChunk); ok {
		col := chunk.New(c.flat, cube.Range{-64, 319})
		for y := range int16(100) {
			for i := range uint8(255) {
				col.SetBlock(i>>4, y-64, i&15, 0, uint32(y)*200+uint32(i%16))
			}
		}
		data := chunk.Encode(col, chunk.NetworkEncoding)
		var raw []byte
		for _, sub := range data.SubChunks {
			raw = append(raw, sub...)
		}
		raw = append(append(raw, data.Biomes...), 0)
		pk = &packet.LevelChunk{Position: p.Position, Dimension: p.Dimension, SubChunkCount: uint32(len(data.SubChunks)), RawPayload: raw}
	}
	return c.Conn.WritePacket(pk)
}
