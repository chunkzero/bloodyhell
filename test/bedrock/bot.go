package main

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"math"
	"net"
	"os"
	"reflect"
	"strings"
	"sync"
	"time"

	"github.com/df-mc/dragonfly/server/entity/effect"
	"github.com/df-mc/dragonfly/server/world"
	"github.com/go-gl/mathgl/mgl32"
	"github.com/google/uuid"
	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/protocol"
	"github.com/sandertv/gophertunnel/minecraft/protocol/login"
	"github.com/sandertv/gophertunnel/minecraft/protocol/packet"
)

const (
	eyeHeight = 1.62
	walkSpeed = 0.2158 // Blocks per tick.
	exitError = 1      // The server broke the protocol or could not be joined.
	exitKick  = 2      // The server ended the connection.
)

type entity struct {
	unique          int64
	kind, name      string
	player          bool
	x, y, z         float32
	yaw, pitch, hed float32
}

type bot struct {
	name   string
	radius int32
	record *os.File
	// account is nil for a player who signs its own login.
	account *account
	conn   *minecraft.Conn
	pool   packet.Pool
	shield int32
	exit   chan int

	mu       sync.Mutex
	over     bool
	terrain  *terrain
	self     uint64
	gameMode int32
	pos      mgl32.Vec3 // Feet.
	yaw      float32
	pitch    float32
	target   *mgl32.Vec3
	sneaking bool
	dead     bool
	keys     []int // Input flags for as long as they are held.
	tick     uint64
	flags    []int                           // Input flags for the next tick only.
	queue    []func(*packet.PlayerAuthInput) // One action per tick.
	win      windows
	held     int
	request  int32
	items    map[int32]string
	entities map[uint64]*entity
	defined  map[string][]any // The properties of each kind of entity.
	listed   map[uuid.UUID]bool
	screen   protocol.Optional[uint32]
	changing bool
}

// tap is the default protocol. It hands the bot the connection while Dial still runs, because a server may send
// chunks, and wait for sub chunk requests, before it spawns the player.
type tap struct {
	minecraft.Protocol
	b *bot
}

func (t tap) ConvertFromLatest(pk packet.Packet, conn *minecraft.Conn) []packet.Packet {
	if t.b.conn == nil {
		t.b.conn = conn
	}
	if r, ok := pk.(*packet.RequestChunkRadius); ok {
		r.ChunkRadius, r.MaxChunkRadius = t.b.radius, uint8(t.b.radius)
	}
	if l, ok := pk.(*packet.Login); ok && t.b.account != nil {
		request, err := t.b.account.signIn(l.ConnectionRequest)
		if err != nil {
			panic(err)
		}
		l.ConnectionRequest = request
	}
	return []packet.Packet{pk}
}

func runBot(network, address, name string, radius int32, record, issuer, bad string) int {
	world.DefaultBlockRegistry.Finalize()
	b := &bot{
		name: name, radius: radius, pool: packet.NewServerPool(), exit: make(chan int, 1), terrain: newTerrain(),
		items: map[int32]string{}, entities: map[uint64]*entity{}, defined: map[string][]any{}, listed: map[uuid.UUID]bool{}, request: 1,
		win: windows{items: map[place]protocol.ItemInstance{}, undo: map[int32]map[place]protocol.ItemInstance{}},
	}
	if record != "" {
		file, err := os.Create(record)
		if err != nil {
			emit("error", fields{"message": err.Error()})
			return exitError
		}
		defer file.Close()
		b.record = file
	}
	if network == "nethernet" {
		address = "http://" + address
	}
	dialer := minecraft.Dialer{
		ErrorLog: slog.New(slog.NewTextHandler(os.Stderr, nil)),
		// The same name always gets the same identity, as with a real account.
		IdentityData: login.IdentityData{DisplayName: name, Identity: uuid.NewMD5(uuid.NameSpaceOID, []byte(name)).String()},
		ClientData: login.ClientData{
			DeviceOS: protocol.DeviceWin10, LanguageCode: "en_US",
			CurrentInputMode: packet.InputModeMouse, DefaultInputMode: packet.InputModeMouse,
		},
		Protocol:                   tap{minecraft.DefaultProtocol, b},
		PacketFunc:                 b.packet,
		DisconnectOnUnknownPackets: true,
		DisconnectOnInvalidPackets: true,
		DisablePortFollowing:       true,
	}
	go func() {
		conn, err := b.dial(dialer, network, address, issuer, bad)
		if err != nil {
			b.end(exitError, "error", fields{"message": err.Error()})
			return
		}
		b.mu.Lock()
		data := conn.GameData()
		packs := []string{}
		for _, p := range conn.ResourcePacks() {
			packs = append(packs, fmt.Sprintf("%s %s %d bytes", p.Name(), p.Version(), p.Len()))
		}
		emit("spawned", fields{
			"name": name, "id": b.self, "x": b.pos[0], "y": b.pos[1], "z": b.pos[2], "yaw": b.yaw, "pitch": b.pitch,
			"gameMode": b.gameMode, "dimension": b.terrain.dimension, "radius": data.ChunkRadius,
			"world": data.WorldName, "hashedBlockIds": b.terrain.hashed, "packs": packs,
		})
		b.mu.Unlock()
		go b.input()
		go b.ticks()
		// Every packet was already handled in b.packet, this only empties the queue.
		for err == nil {
			_, err = conn.ReadBytes()
		}
		b.end(exitKick, "disconnect", fields{"reason": -1, "message": err.Error()})
	}()
	code := <-b.exit
	if b.conn != nil {
		_ = b.conn.Close()
	}
	return code
}

func (b *bot) dial(dialer minecraft.Dialer, network, address, issuer, bad string) (*minecraft.Conn, error) {
	if issuer == "" {
		return dialer.Dial(network, address)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	b.account = &account{issuer: issuer, name: b.name, bad: bad}
	return dialer.DialContextNetwork(ctx, b.account, address)
}

// end reports why the session is over. Only the first reason counts.
func (b *bot) end(code int, event string, f fields) {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.endLocked(code, event, f)
}

func (b *bot) endLocked(code int, event string, f fields) {
	if !b.over {
		b.over = true
		emit(event, f)
		b.exit <- code
	}
}

func (b *bot) send(pk packet.Packet) { _ = b.conn.WritePacket(pk) }

// packet sees every packet in the order of the wire, before gophertunnel acts on it.
func (b *bot) packet(header packet.Header, payload []byte, src, _ net.Addr) {
	if src.String() == b.conn.LocalAddr().String() {
		return
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.over {
		return
	}
	if b.record != nil {
		line := &strings.Builder{}
		var head strings.Builder
		_ = header.Write(&head)
		fmt.Fprintf(line, "%x%x\n", head.String(), payload)
		_, _ = b.record.WriteString(line.String())
	}
	pk, err := decode(b.pool, header.PacketID, payload, &b.shield)
	if err == nil {
		err = b.handle(pk)
	}
	if err != nil {
		b.endLocked(exitError, "error", fields{"message": err.Error(), "packetId": header.PacketID})
	}
}

func warn(format string, args ...any) {
	emit("warning", fields{"message": fmt.Sprintf(format, args...)})
}

func (b *bot) handle(pk packet.Packet) error {
	switch pk := pk.(type) {
	case *packet.Disconnect:
		b.endLocked(exitKick, "disconnect", fields{"reason": pk.Reason, "message": pk.Message})
	case *packet.DimensionData:
		for _, d := range pk.Definitions {
			b.terrain.ranges[d.DimensionType] = [2]int32{d.MinimumY >> 4, d.HeightRange >> 4}
		}
	case *packet.StartGame:
		return b.startGame(pk)
	case *packet.ItemRegistry:
		for _, item := range pk.Items {
			b.items[int32(item.RuntimeID)] = item.Name
		}
	case *packet.PlayStatus:
		if pk.Status == packet.PlayStatusPlayerSpawn {
			b.send(&packet.ServerBoundLoadingScreen{Type: packet.LoadingScreenTypeEnd, LoadingScreenID: b.screen})
			if b.changing {
				b.changing = false
				b.send(&packet.PlayerAction{EntityRuntimeID: b.self, ActionType: protocol.PlayerActionDimensionChangeDone})
			}
		}
	case *packet.ChangeDimension:
		b.terrain.dimension, b.terrain.columns, b.terrain.actors = pk.Dimension, map[[2]int32][]subChunk{}, map[[3]int32]map[string]any{}
		b.entities = map[uint64]*entity{}
		b.pos, b.target, b.screen, b.changing = pk.Position.Sub(mgl32.Vec3{0, eyeHeight}), nil, pk.LoadingScreenID, true
		b.send(&packet.ServerBoundLoadingScreen{Type: packet.LoadingScreenTypeStart, LoadingScreenID: b.screen})
		emit("dimension", fields{"dimension": pk.Dimension, "x": b.pos[0], "y": b.pos[1], "z": b.pos[2]})
	case *packet.NetworkStackLatency:
		if pk.NeedsResponse {
			b.send(&packet.NetworkStackLatency{Timestamp: pk.Timestamp})
		}

	case *packet.LevelChunk:
		count, err := b.terrain.levelChunk(pk)
		if err != nil {
			return fmt.Errorf("LevelChunk %v: %w", pk.Position, err)
		}
		if count == 0 {
			emit("chunk", fields{"x": pk.Position.X(), "z": pk.Position.Z(), "requested": false})
			return nil
		}
		offsets := make([]protocol.SubChunkOffset, count)
		for i := range offsets {
			offsets[i][1] = int8(i)
		}
		b.send(&packet.SubChunkRequest{
			Dimension: pk.Dimension, Offsets: offsets,
			Position: protocol.SubChunkPos{pk.Position.X(), b.terrain.ranges[pk.Dimension][0], pk.Position.Z()},
		})
	case *packet.SubChunk:
		if pk.Dimension != b.terrain.dimension {
			return nil // A late answer from the dimension the player just left.
		}
		if pk.CacheEnabled {
			return errors.New("SubChunk: blob cache used although the client disabled it")
		}
		for _, e := range pk.SubChunkEntries {
			complete, err := b.terrain.subChunk(pk.Position, e)
			if err != nil {
				return fmt.Errorf("SubChunk %v + %v: %w", pk.Position, e.Offset, err)
			}
			if complete {
				emit("chunk", fields{"x": pk.Position.X() + int32(e.Offset[0]), "z": pk.Position.Z() + int32(e.Offset[2]), "requested": true})
			}
		}
	case *packet.UpdateBlock:
		return b.updateBlock(pk.Position, pk.NewBlockRuntimeID, pk.Layer)
	case *packet.UpdateBlockSynced:
		return b.updateBlock(pk.Position, pk.NewBlockRuntimeID, pk.Layer)
	case *packet.UpdateSubChunkBlocks:
		for layer, entries := range [][]protocol.BlockChangeEntry{pk.Blocks, pk.Extra} {
			for _, e := range entries {
				if err := b.updateBlock(e.BlockPos, e.BlockRuntimeID, uint32(layer)); err != nil {
					return err
				}
			}
		}

	case *packet.BlockActorData:
		b.terrain.actors[pk.Position] = pk.NBTData
		emit("block_entity", fields{"x": pk.Position.X(), "y": pk.Position.Y(), "z": pk.Position.Z(), "data": pk.NBTData})

	case *packet.PlayerList:
		for _, e := range pk.Entries {
			b.listed[e.UUID] = e.ActionType == protocol.PlayerListActionAdd
			emit("player_list", fields{"added": b.listed[e.UUID], "uuid": e.UUID.String(), "name": e.Username})
		}
	case *packet.AddPlayer:
		if !b.listed[pk.UUID] {
			warn("AddPlayer for %s without a PlayerList entry: a real client has no skin for it", pk.Username)
		}
		b.add(pk.EntityRuntimeID, entity{pk.AbilityData.EntityUniqueID, "minecraft:player", pk.Username, true,
			pk.Position[0], pk.Position[1], pk.Position[2], pk.Yaw, pk.Pitch, pk.HeadYaw})
	case *packet.AddActor:
		name, _ := pk.EntityMetadata[protocol.EntityDataKeyName].(string)
		b.add(pk.EntityRuntimeID, entity{pk.EntityUniqueID, pk.EntityType, name, false,
			pk.Position[0], pk.Position[1], pk.Position[2], pk.Yaw, pk.Pitch, pk.HeadYaw})
		b.properties(pk.EntityRuntimeID, pk.EntityProperties)
	case *packet.SyncActorProperty:
		kind, _ := pk.PropertyData["type"].(string)
		b.defined[kind], _ = pk.PropertyData["properties"].([]any)
	case *packet.BiomeDefinitionList:
		for _, d := range pk.BiomeDefinitions {
			if d.NameIndex < 0 || int(d.NameIndex) >= len(pk.StringList) {
				warn("biome %d has no name", d.BiomeID)
			} else if d.BiomeID >= 0 { // Vanilla's have none, since the client knows them.
				b.terrain.names[uint32(d.BiomeID)] = pk.StringList[d.NameIndex]
			}
		}
	case *packet.AddItemActor:
		b.add(pk.EntityRuntimeID, entity{unique: pk.EntityUniqueID, kind: "minecraft:item", name: b.items[pk.Item.Stack.NetworkID],
			x: pk.Position[0], y: pk.Position[1], z: pk.Position[2]})
	case *packet.AddPainting:
		b.add(pk.EntityRuntimeID, entity{unique: pk.EntityUniqueID, kind: "minecraft:painting", name: pk.Title,
			x: pk.Position[0], y: pk.Position[1], z: pk.Position[2]})
	case *packet.RemoveActor:
		for id, e := range b.entities {
			if e.unique == pk.EntityUniqueID {
				delete(b.entities, id)
				emit("entity_removed", fields{"id": id, "type": e.kind, "name": e.name})
				return nil
			}
		}
		warn("RemoveActor for unknown unique ID %d", pk.EntityUniqueID)
	case *packet.MovePlayer:
		b.move(pk.EntityRuntimeID, pk.Position, pk.Yaw, pk.Pitch, pk.HeadYaw, "teleported")
	case *packet.MoveActorAbsolute:
		b.move(pk.EntityRuntimeID, pk.Position, pk.Rotation[1], pk.Rotation[0], pk.Rotation[2], "teleported")
	case *packet.MoveActorDelta:
		if e := b.entities[pk.EntityRuntimeID]; e != nil {
			eye := e.eye()
			or := func(o protocol.Optional[float32], current float32) float32 {
				if v, ok := o.Value(); ok {
					return v
				}
				return current
			}
			b.move(pk.EntityRuntimeID, mgl32.Vec3{or(pk.PositionX, e.x), or(pk.PositionY, e.y+eye), or(pk.PositionZ, e.z)},
				or(pk.RotationY, e.yaw), or(pk.RotationX, e.pitch), or(pk.RotationYHead, e.hed), "teleported")
		}
	case *packet.SetActorMotion:
		if b.entities[pk.EntityRuntimeID] == nil && pk.EntityRuntimeID != b.self {
			warn("motion of unknown entity %d", pk.EntityRuntimeID)
			return nil
		}
		emit("entity_velocity", fields{"id": pk.EntityRuntimeID, "x": pk.Velocity[0], "y": pk.Velocity[1], "z": pk.Velocity[2]})
	case *packet.CorrectPlayerMovePrediction:
		b.move(b.self, pk.Position, pk.Rotation[1], pk.Rotation[0], pk.Rotation[1], "corrected")

	case *packet.SetActorData:
		if b.known(pk.EntityRuntimeID, "metadata") {
			emit("entity_data", fields{"id": pk.EntityRuntimeID, "data": metadata(pk.EntityMetadata)})
			b.properties(pk.EntityRuntimeID, pk.EntityProperties)
		}
	case *packet.UpdateAttributes:
		values := fields{}
		for _, a := range pk.Attributes {
			if a.Value < a.Min || a.Value > a.Max {
				warn("attribute %s is %v, outside of %v to %v", a.Name, a.Value, a.Min, a.Max)
			}
			values[strings.TrimPrefix(a.Name, "minecraft:")] = a.Value
			if a.Name == "minecraft:health" && pk.EntityRuntimeID == b.self {
				b.dead = a.Value <= 0
			}
		}
		if b.known(pk.EntityRuntimeID, "attributes") {
			emit("attributes", fields{"id": pk.EntityRuntimeID, "values": values})
		}
	case *packet.MobEffect:
		e, ok := effect.ByID(int(pk.EffectType))
		if !ok {
			warn("effect %d does not exist", pk.EffectType)
		}
		if b.known(pk.EntityRuntimeID, "effect") {
			emit("effect", fields{"id": pk.EntityRuntimeID, "effect": strings.TrimPrefix(fmt.Sprintf("%T", e), "effect."), "operation": pk.Operation, "amplifier": pk.Amplifier, "ticks": pk.Duration})
		}
	case *packet.ActorEvent:
		if b.known(pk.EntityRuntimeID, "event") {
			emit("entity_event", fields{"id": pk.EntityRuntimeID, "what": pk.EventType})
		}
	case *packet.SetActorLink:
		l := pk.EntityLink
		emit("link", fields{"vehicle": l.RiddenEntityUniqueID, "rider": l.RiderEntityUniqueID, "type": l.Type})
	case *packet.MobEquipment:
		if b.known(pk.EntityRuntimeID, "equipment") {
			if pk.EntityRuntimeID == b.self {
				b.held = int(pk.HotBarSlot)
			}
			emit("equipment", fields{"id": pk.EntityRuntimeID, "self": pk.EntityRuntimeID == b.self, "slot": pk.HotBarSlot, "window": pk.WindowID, "item": b.items[pk.NewItem.Stack.NetworkID]})
		}
	case *packet.ChunkRadiusUpdated:
		emit("radius", fields{"radius": pk.ChunkRadius})
	case *packet.MobArmourEquipment:
		if b.known(pk.EntityRuntimeID, "armor") {
			emit("armor", fields{"id": pk.EntityRuntimeID, "helmet": b.items[pk.Helmet.Stack.NetworkID], "chestplate": b.items[pk.Chestplate.Stack.NetworkID]})
		}
	case *packet.DeathInfo:
		emit("died", fields{"cause": pk.Cause, "messages": pk.Messages})
	case *packet.Respawn:
		emit("respawn", fields{"state": pk.State, "x": pk.Position[0], "y": pk.Position[1], "z": pk.Position[2]})
	case *packet.TakeItemActor:
		emit("taken", fields{"item": pk.ItemEntityRuntimeID, "by": pk.TakerEntityRuntimeID})
	case *packet.ClientStartItemCooldown:
		emit("cooldown", fields{"category": pk.Category, "ticks": pk.Duration})
	case *packet.UpdateAbilities:
		on, speed := uint32(0), float32(0)
		for _, l := range pk.AbilityData.Layers {
			on, speed = on|l.Values, l.FlySpeed
		}
		emit("abilities", fields{"mayFly": on&protocol.AbilityMayFly != 0, "flying": on&protocol.AbilityFlying != 0, "invulnerable": on&protocol.AbilityInvulnerable != 0,
			"flySpeed": speed, "permission": pk.AbilityData.PlayerPermissions, "commands": pk.AbilityData.CommandPermissions})

	case *packet.SetPlayerGameType:
		b.gameMode = pk.GameType
		emit("game_mode", fields{"gameMode": pk.GameType})
	case *packet.Text:
		types := []string{"raw", "chat", "translation", "popup", "jukebox_popup", "tip", "system", "whisper", "announcement", "object_whisper", "object", "object_announcement"}
		emit("chat", fields{"type": types[pk.TextType], "source": pk.SourceName, "message": pk.Message, "parameters": pk.Parameters})
	case *packet.AvailableCommands:
		all, err := commandUsage(pk)
		if err != nil {
			return err
		}
		emit("commands", fields{"usage": all})
	case *packet.CommandOutput:
		messages := []fields{}
		for _, m := range pk.OutputMessages {
			messages = append(messages, fields{"success": m.Success, "message": m.Message, "parameters": m.Parameters})
		}
		emit("command_output", fields{"successCount": pk.SuccessCount, "messages": messages})
	case *packet.ScriptMessage:
		emit("message", fields{"channel": pk.Identifier, "data": string(pk.Data)})
	case *packet.ClientBoundCloseForm:
		emit("form_closed", nil)
	case *packet.ModalFormRequest:
		if !json.Valid(pk.FormData) {
			return fmt.Errorf("ModalFormRequest: form %d is not valid JSON", pk.FormID)
		}
		emit("form", fields{"id": pk.FormID, "data": json.RawMessage(pk.FormData)})
	case *packet.PlayerSkin:
		emit("skin", fields{"uuid": pk.UUID.String(), "skin": pk.Skin.SkinID, "width": pk.Skin.SkinImageWidth, "height": pk.Skin.SkinImageHeight,
			"bytes": len(pk.Skin.SkinData), "geometry": string(pk.Skin.SkinResourcePatch), "trusted": pk.Skin.Trusted})
	case *packet.SpawnParticleEffect:
		variables, _ := pk.MoLangVariables.Value()
		if len(variables) > 0 && !json.Valid(variables) {
			return errors.New("SpawnParticleEffect: the variables are not valid JSON")
		}
		emit("particle", fields{"name": pk.ParticleName, "position": pk.Position, "dimension": pk.Dimension, "variables": string(variables)})
	case *packet.Transfer:
		b.endLocked(exitKick, "transfer", fields{"address": pk.Address, "port": pk.Port})
	case *packet.SetTitle, *packet.PlaySound, *packet.StopSound, *packet.LevelEvent, *packet.LevelSoundEvent, *packet.BossEvent,
		*packet.SetDisplayObjective, *packet.RemoveObjective, *packet.SetScore, *packet.SetTime, *packet.GameRulesChanged,
		*packet.OpenSign, *packet.ToastRequest, *packet.ClientBoundMapItemData, *packet.LocatorBar:
		emit("shown", fields{"type": nameOf(pk), "data": nameOf(pk) + fmt.Sprintf("%+v", reflect.ValueOf(pk).Elem())})
	default:
		if b.window(pk) {
			return nil
		}
		emit("packet", fields{"type": nameOf(pk), "id": pk.ID()})
	}
	return nil
}

func (b *bot) known(id uint64, what string) bool {
	if b.entities[id] == nil && id != b.self {
		warn("%s of unknown entity %d", what, id)
		return false
	}
	return true
}

// metadata names what the tests ask for and leaves everything else a number.
func metadata(data protocol.EntityMetadata) fields {
	names := map[uint32]string{
		protocol.EntityDataKeyVariant: "variant", protocol.EntityDataKeyColorIndex: "color", protocol.EntityDataKeyName: "name", protocol.EntityDataKeyScale: "scale",
		protocol.EntityDataKeyLeashHolder: "leashHolder", protocol.EntityDataKeySeatOffset: "seat", protocol.EntityDataKeyBedPosition: "bed",
	}
	flags := map[uint8]string{
		protocol.EntityDataFlagOnFire: "onFire", protocol.EntityDataFlagSneaking: "sneaking", protocol.EntityDataFlagRiding: "riding", protocol.EntityDataFlagUsingItem: "usingItem",
		protocol.EntityDataFlagInvisible: "invisible", protocol.EntityDataFlagBaby: "baby", protocol.EntityDataFlagLeashed: "leashed", protocol.EntityDataFlagSleeping: "sleeping",
		protocol.EntityDataFlagSwimming: "swimming", protocol.EntityDataFlagGliding: "gliding",
	}
	out, on := fields{}, []string{}
	for key, value := range data {
		if name, ok := names[key]; ok {
			out[name] = value
		}
	}
	for bit := uint8(0); bit < 126; bit++ {
		half, _ := data[[]uint32{protocol.EntityDataKeyFlags, protocol.EntityDataKeyFlagsTwo}[bit/64]].(int64)
		if name, ok := flags[bit]; ok && half&(1<<(bit%64)) != 0 {
			on = append(on, name)
		}
	}
	out["flags"] = on
	return out
}

func (b *bot) startGame(pk *packet.StartGame) error {
	b.self, b.gameMode, b.yaw, b.pitch = pk.EntityRuntimeID, pk.PlayerGameMode, pk.Yaw, pk.Pitch
	if b.gameMode == 5 {
		b.gameMode = pk.WorldGameMode
	}
	b.pos = pk.PlayerPosition.Sub(mgl32.Vec3{0, eyeHeight})
	b.terrain.hashed, b.terrain.dimension = pk.UseBlockNetworkIDHashes, pk.Dimension
	if !pk.PlayerMovementSettings.ServerAuthoritativeBlockBreaking {
		return errors.New("StartGame: only server-authoritative block breaking is supported")
	}
	sent, missing := map[string]bool{}, 0
	for _, block := range pk.Blocks {
		sent[block.Name] = true
		if _, known := world.DefaultBlockRegistry.DefaultProperties(block.Name); !known {
			return fmt.Errorf("StartGame: custom block %s would change the block palette, which is not supported", block.Name)
		}
	}
	for _, block := range world.DataDrivenBlocks() {
		if !sent[block.Name] {
			missing++
		}
	}
	if missing > 0 {
		warn("StartGame leaves out %d vanilla data-driven blocks: a real client's block palette may differ", missing)
	}
	b.send(&packet.ServerBoundLoadingScreen{Type: packet.LoadingScreenTypeStart})
	return nil
}

func (b *bot) updateBlock(pos protocol.BlockPos, id, layer uint32) error {
	rid, err := b.terrain.resolve(id)
	if err != nil || layer > 1 {
		return fmt.Errorf("block update at %v on layer %d: %v", pos, layer, err)
	}
	b.terrain.set(pos.X(), pos.Y(), pos.Z(), int(layer), rid)
	name, states, _ := world.DefaultBlockRegistry.RuntimeIDToState(rid)
	emit("block_update", fields{"x": pos.X(), "y": pos.Y(), "z": pos.Z(), "layer": layer, "name": name, "states": states})
	return nil
}

// eye is the height that is added to the position of players in movement packets, but not in AddPlayer.
func (e *entity) eye() float32 {
	if e.player {
		return eyeHeight
	}
	return 0
}

func (e *entity) fields(id uint64) fields {
	return fields{"id": id, "type": e.kind, "name": e.name, "x": e.x, "y": e.y, "z": e.z, "yaw": e.yaw, "pitch": e.pitch, "headYaw": e.hed}
}

// properties reports those of an entity by their names. One the server never defined crashes the real client.
func (b *bot) properties(id uint64, p protocol.EntityProperties) {
	if len(p.IntegerProperties) == 0 {
		return
	}
	values := fields{}
	for _, v := range p.IntegerProperties {
		defined := b.defined[b.entities[id].kind]
		if int(v.Index) >= len(defined) {
			warn("entity %d has property %d, which its kind doesn't", id, v.Index)
			continue
		}
		property, _ := defined[v.Index].(map[string]any)
		words, _ := property["enum"].([]any)
		if v.Value < 0 || int(v.Value) >= len(words) {
			warn("property %v of entity %d can't be %d", property["name"], id, v.Value)
			continue
		}
		values[fmt.Sprint(property["name"])] = words[v.Value]
	}
	emit("entity_properties", fields{"id": id, "values": values})
}

func (b *bot) add(id uint64, e entity) {
	if b.entities[id] != nil || id == b.self {
		warn("entity %d was added twice", id)
	}
	b.entities[id] = &e
	emit("entity_added", e.fields(id))
}

func (b *bot) move(id uint64, pos mgl32.Vec3, yaw, pitch, head float32, self string) {
	if id == b.self {
		b.pos, b.yaw, b.pitch, b.target = pos.Sub(mgl32.Vec3{0, eyeHeight}), yaw, pitch, nil
		b.flags = append(b.flags, packet.InputFlagHandledTeleport)
		emit(self, fields{"x": b.pos[0], "y": b.pos[1], "z": b.pos[2], "yaw": yaw, "pitch": pitch})
		return
	}
	e := b.entities[id]
	if e == nil {
		warn("movement of unknown entity %d", id)
		return
	}
	e.x, e.y, e.z, e.yaw, e.pitch, e.hed = pos[0], pos[1]-e.eye(), pos[2], yaw, pitch, head
	emit("entity_moved", e.fields(id))
}

func (b *bot) ticks() {
	for range time.Tick(time.Second / 20) {
		b.mu.Lock()
		if b.over {
			b.mu.Unlock()
			return
		}
		if !b.changing {
			b.step()
		}
		b.mu.Unlock()
	}
}

// step sends the input of one tick. The bot has no physics: it moves in a straight line at walking speed and
// otherwise stands still, reporting the constant pull of gravity as a client on the ground does.
func (b *bot) step() {
	b.tick++
	sin, cos := math.Sincos(float64(mgl32.DegToRad(b.yaw)))
	pitchSin, pitchCos := math.Sincos(float64(mgl32.DegToRad(b.pitch)))
	pk := &packet.PlayerAuthInput{
		Pitch: b.pitch, Yaw: b.yaw, HeadYaw: b.yaw, InteractPitch: b.pitch, InteractYaw: b.yaw, Tick: b.tick,
		InputData: protocol.NewInputFlags(packet.InputFlagCount), InputMode: packet.InputModeMouse,
		InteractionModel:  packet.InteractionModelCrosshair,
		CameraOrientation: mgl32.Vec3{float32(-sin * pitchCos), float32(-pitchSin), float32(cos * pitchCos)},
		Delta:             mgl32.Vec3{0, -0.0784, 0},
	}
	set := func(on bool, flags ...int) {
		for _, f := range flags {
			if on {
				pk.InputData.Set(f)
			}
		}
	}
	set(true, append(b.flags, packet.InputFlagBlockBreakingDelayEnabled)...)
	set(b.sneaking, packet.InputFlagSneaking, packet.InputFlagSneakDown, packet.InputFlagSneakCurrentRaw)
	set(true, b.keys...)
	b.flags = nil
	if b.target != nil {
		speed := float32(walkSpeed)
		if b.sneaking {
			speed *= 0.3
		}
		delta := b.target.Sub(b.pos)
		arrived := delta.Len() <= speed
		if !arrived {
			delta = delta.Normalize().Mul(speed)
		}
		if flat := (mgl32.Vec2{delta[0], delta[2]}); flat.Len() > 0 {
			flat = flat.Normalize()
			left, ahead := flat[0]*float32(cos)+flat[1]*float32(sin), flat[1]*float32(cos)-flat[0]*float32(sin)
			pk.RawMoveVector = mgl32.Vec2{left, ahead}
			pk.MoveVector, pk.AnalogueMoveVector = pk.RawMoveVector, pk.RawMoveVector
			if b.sneaking {
				pk.MoveVector = pk.MoveVector.Mul(0.3)
			}
			set(ahead > 0.38, packet.InputFlagUp)
			set(ahead < -0.38, packet.InputFlagDown)
			set(left > 0.38, packet.InputFlagLeft)
			set(left < -0.38, packet.InputFlagRight)
		}
		set(delta[1] > 0, packet.InputFlagJumping, packet.InputFlagJumpDown, packet.InputFlagJumpCurrentRaw)
		if delta[1] != 0 {
			pk.Delta[1] = 0
		}
		b.pos, pk.Delta = b.pos.Add(delta), pk.Delta.Add(delta)
		if arrived {
			b.pos, b.target = *b.target, nil
			emit("moved", fields{"x": b.pos[0], "y": b.pos[1], "z": b.pos[2]})
		}
	}
	set(pk.Delta[1] == -0.0784, packet.InputFlagVerticalCollision)
	pk.Position = b.pos.Add(mgl32.Vec3{0, eyeHeight})
	if len(b.queue) > 0 {
		b.queue[0](pk)
		b.queue = b.queue[1:]
	}
	b.send(pk)
}

func (b *bot) input() {
	in := bufio.NewReader(os.Stdin)
	for {
		line, err := in.ReadString('\n')
		b.mu.Lock()
		if line = strings.TrimSpace(line); line == "quit" || err != nil && line == "" {
			b.endLocked(0, "quit", nil)
		} else if line != "" && !b.over {
			verb, rest, _ := strings.Cut(line, " ")
			if err := b.command(verb, rest); err != nil {
				emit("command_error", fields{"command": line, "message": err.Error()})
			}
		}
		over := b.over
		b.mu.Unlock()
		if over {
			return
		}
	}
}
