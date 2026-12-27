package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"strconv"
	"strings"

	"github.com/df-mc/dragonfly/server/world"
	"github.com/go-gl/mathgl/mgl32"
	"github.com/google/uuid"
	"github.com/sandertv/gophertunnel/minecraft/protocol"
	"github.com/sandertv/gophertunnel/minecraft/protocol/packet"
)

func numbers(text string, least, most int) ([]float64, error) {
	words := strings.Fields(text)
	if len(words) < least || len(words) > most {
		return nil, fmt.Errorf("expected %d to %d numbers", least, most)
	}
	out := make([]float64, len(words))
	for i, w := range words {
		var err error
		if out[i], err = strconv.ParseFloat(w, 32); err != nil {
			return nil, err
		}
	}
	return out, nil
}

func blockPos(n []float64) protocol.BlockPos {
	return protocol.BlockPos{int32(n[0]), int32(n[1]), int32(n[2])}
}

// command runs one line of stdin.
func (b *bot) command(verb, rest string) error {
	switch verb {
	case "move":
		n, err := numbers(rest, 5, 5)
		if err != nil {
			return err
		}
		b.target = &mgl32.Vec3{float32(n[0]), float32(n[1]), float32(n[2])}
		b.yaw, b.pitch = float32(n[3]), float32(n[4])
	case "chat":
		b.send(&packet.Text{TextType: packet.TextTypeChat, SourceName: b.name, Message: rest})
	case "command":
		b.send(&packet.CommandRequest{
			CommandLine:   "/" + strings.TrimPrefix(rest, "/"),
			CommandOrigin: protocol.CommandOrigin{Origin: protocol.CommandOriginPlayer, UUID: uuid.New()},
			Version:       "latest",
		})
	case "message":
		channel, data, _ := strings.Cut(rest, " ")
		b.send(&packet.ScriptMessage{Identifier: channel, Data: []byte(data)})
	case "break":
		n, err := numbers(rest, 3, 4)
		if err != nil {
			return err
		}
		ticks := 20
		if b.gameMode == packet.GameTypeCreative {
			ticks = 0
		}
		if len(n) == 4 {
			ticks = int(n[3])
		}
		b.breakBlock(blockPos(n), ticks)
	case "touch":
		n, err := numbers(rest, 3, 3)
		if err != nil {
			return err
		}
		for _, action := range []int32{protocol.PlayerActionStartBreak, protocol.PlayerActionAbortBreak} {
			b.queue = append(b.queue, func(pk *packet.PlayerAuthInput) {
				pk.BlockActions = protocol.Option([]protocol.PlayerBlockAction{{Action: action, BlockPos: blockPos(n), Face: 1}})
				pk.InputData.Set(packet.InputFlagPerformBlockActions)
			})
		}
	case "view":
		n, err := numbers(rest, 1, 1)
		if err != nil {
			return err
		}
		b.radius = int32(n[0])
		b.send(&packet.RequestChunkRadius{ChunkRadius: b.radius, MaxChunkRadius: uint8(b.radius)})
	case "place":
		n, err := numbers(rest, 4, 4)
		if err != nil {
			return err
		}
		return b.place(blockPos(n), int32(n[3]))
	case "hold":
		n, err := numbers(rest, 1, 1)
		if err != nil || n[0] < 0 || n[0] > 8 {
			return errors.New("expected a slot from 0 to 8")
		}
		b.held = int(n[0])
		item, slot := b.win.items[place{0, uint32(b.held)}], byte(b.held)
		b.send(&packet.MobEquipment{EntityRuntimeID: b.self, NewItem: item, InventorySlot: slot, HotBarSlot: slot})
		emit("held", fields{"slot": b.held, "item": b.items[item.Stack.NetworkID], "count": item.Stack.Count})
	case "sneak":
		if rest != "on" && rest != "off" {
			return errors.New("expected on or off")
		}
		if on := rest == "on"; on != b.sneaking {
			b.sneaking = on
			if on {
				b.flags = append(b.flags, packet.InputFlagStartSneaking, packet.InputFlagSneakPressedRaw)
			} else {
				b.flags = append(b.flags, packet.InputFlagStopSneaking, packet.InputFlagSneakReleasedRaw)
			}
		}
	case "input":
		all := map[string]int{"forward": packet.InputFlagUp, "backward": packet.InputFlagDown, "left": packet.InputFlagLeft, "right": packet.InputFlagRight,
			"jump": packet.InputFlagJumping, "sneak": packet.InputFlagSneaking, "sprint": packet.InputFlagSprinting}
		b.keys = nil
		for _, key := range strings.Fields(rest) {
			flag, ok := all[key]
			if !ok {
				return errors.New("unknown key " + key)
			}
			b.keys = append(b.keys, flag)
		}
	case "attack", "interact":
		target, err := b.find(rest)
		if err != nil {
			return err
		}
		action := int32(protocol.UseItemOnEntityActionInteract)
		if verb == "attack" {
			action = protocol.UseItemOnEntityActionAttack
			b.swing(packet.AnimateSwingSourceAttack)
		}
		b.send(&packet.InventoryTransaction{TransactionData: &protocol.UseItemOnEntityTransactionData{
			TargetEntityRuntimeID: target, ActionType: action, HotBarSlot: int32(b.held), HeldItem: b.win.items[place{0, uint32(b.held)}],
			Position: b.pos.Add(mgl32.Vec3{0, eyeHeight}), ClickedPosition: mgl32.Vec3{0, 0.5, 0},
		}})
	case "use":
		b.send(&packet.InventoryTransaction{TransactionData: &protocol.UseItemTransactionData{
			ActionType: protocol.UseItemActionClickAir, TriggerType: protocol.TriggerTypePlayerInput, BlockFace: 255,
			HotBarSlot: int32(b.held), HeldItem: b.win.items[place{0, uint32(b.held)}], Position: b.pos.Add(mgl32.Vec3{0, eyeHeight}), ClientPrediction: protocol.ClientPredictionSuccess,
		}})
	case "release":
		b.send(&packet.InventoryTransaction{TransactionData: &protocol.ReleaseItemTransactionData{
			ActionType: protocol.ReleaseItemActionRelease, HotBarSlot: int32(b.held), HeldItem: b.win.items[place{0, uint32(b.held)}], HeadPosition: b.pos.Add(mgl32.Vec3{0, eyeHeight}),
		}})
	case "fly":
		b.flags = append(b.flags, map[bool]int{true: packet.InputFlagStartFlying, false: packet.InputFlagStopFlying}[rest == "on"])
	case "respawn":
		if !b.dead {
			return errors.New("the player is alive")
		}
		b.send(&packet.Respawn{State: packet.RespawnStateClientReadyToSpawn, EntityRuntimeID: b.self})
		b.send(&packet.PlayerAction{EntityRuntimeID: b.self, ActionType: protocol.PlayerActionRespawn, BlockFace: -1})
	case "swing":
		b.swing(packet.AnimateSwingSourceAttack)
		b.flags = append(b.flags, packet.InputFlagMissedSwing)
	case "block":
		n, err := numbers(rest, 3, 3)
		if err != nil {
			return err
		}
		p := blockPos(n)
		answer := fields{"x": p.X(), "y": p.Y(), "z": p.Z()}
		rid, loaded := b.terrain.block(p.X(), p.Y(), p.Z(), 0)
		if answer["loaded"] = loaded; loaded {
			answer["name"], answer["states"], _ = world.DefaultBlockRegistry.RuntimeIDToState(rid)
			answer["biome"] = b.terrain.biome(p.X(), p.Y(), p.Z())
			if extra, _ := b.terrain.block(p.X(), p.Y(), p.Z(), 1); extra != world.DefaultBlockRegistry.AirRuntimeID() {
				answer["extraName"], answer["extraStates"], _ = world.DefaultBlockRegistry.RuntimeIDToState(extra)
			}
		}
		if data := b.terrain.actors[p]; data != nil {
			answer["blockEntity"] = data
		}
		emit("block", answer)
	case "pick_block":
		n, err := numbers(rest, 3, 3)
		if err != nil {
			return err
		}
		b.send(&packet.BlockPickRequest{Position: blockPos(n), HotBarSlot: byte(b.held)})
	case "skin":
		pixels := make([]byte, 64*64*4)
		for i := range pixels {
			pixels[i] = 0xff
		}
		b.send(&packet.PlayerSkin{UUID: uuid.MustParse(b.conn.IdentityData().Identity), Skin: protocol.Skin{
			SkinID: rest, FullID: rest, SkinImageWidth: 64, SkinImageHeight: 64, SkinData: pixels,
			SkinResourcePatch: []byte(`{"geometry":{"default":"geometry.humanoid.custom"}}`),
		}})
	case "form":
		id, answer, _ := strings.Cut(rest, " ")
		form, err := strconv.ParseUint(id, 10, 32)
		if err != nil {
			return err
		}
		response := &packet.ModalFormResponse{FormID: uint32(form)}
		if answer == "close" {
			response.CancelReason = protocol.Option[uint8](packet.ModalFormCancelReasonUserClosed)
		} else if answer == "busy" {
			response.CancelReason = protocol.Option[uint8](packet.ModalFormCancelReasonUserBusy)
		} else if json.Valid([]byte(answer)) {
			response.ResponseData = protocol.Option([]byte(answer))
		} else {
			return errors.New("expected JSON, close or busy")
		}
		b.send(response)
	case "request":
		return b.ask(rest)
	case "inventory":
		b.send(&packet.Interact{ActionType: packet.InteractActionOpenInventory, TargetEntityRuntimeID: b.self})
	case "close":
		b.closeWindow()
	case "window":
		b.report()
	case "throw":
		n, err := numbers(rest, 1, 1)
		if err != nil {
			return err
		}
		b.throw(uint16(n[0]))
	case "sign": // sign X Y Z TEXT, on the front
		words := strings.SplitN(rest, " ", 4)
		if len(words) < 4 {
			return errors.New("expected a position and text")
		}
		n, err := numbers(strings.Join(words[:3], " "), 3, 3)
		if err != nil {
			return err
		}
		b.send(&packet.BlockActorData{Position: blockPos(n), NBTData: map[string]any{"id": "Sign", "FrontText": map[string]any{"Text": strings.ReplaceAll(words[3], "|", "\n")}}})
	case "book": // book SLOT TEXT [TITLE], which signs it
		words := strings.Fields(rest)
		if len(words) < 2 {
			return errors.New("expected a slot and text")
		}
		slot, err := strconv.Atoi(words[0])
		if err != nil {
			return err
		}
		b.send(&packet.BookEdit{InventorySlot: int32(slot), ActionType: packet.BookActionReplacePage, Text: words[1]})
		if len(words) > 2 {
			b.send(&packet.BookEdit{InventorySlot: int32(slot), ActionType: packet.BookActionSign, Title: words[2], Author: b.name})
		}
	case "map":
		id, err := strconv.ParseInt(rest, 10, 64)
		if err != nil {
			return err
		}
		b.send(&packet.MapInfoRequest{MapID: id})
	case "offhand":
		b.send(&packet.PlayerAction{EntityRuntimeID: b.self, ActionType: protocol.PlayerActionSwapOffhand})
	default:
		return errors.New("unknown command")
	}
	return nil
}

// find takes an id, a player's name, or a type like pig for the last one of it.
func (b *bot) find(which string) (uint64, error) {
	if id, err := strconv.ParseUint(which, 10, 64); err == nil {
		return id, nil
	}
	last := uint64(0)
	for id, e := range b.entities {
		if (e.name == which || e.kind == "minecraft:"+which) && id > last {
			last = id
		}
	}
	if last == 0 {
		return 0, errors.New("no entity " + which)
	}
	return last, nil
}

// commandUsage lists every way to write the commands, with a list's values if they are few. A place outside of the packet's
// lists crashes the real client.
func commandUsage(pk *packet.AvailableCommands) ([]string, error) {
	list := func(name string, values []string) string {
		if len(values) > 8 {
			return name
		}
		return strings.Join(values, "|")
	}
	fixed := func(i uint32) (string, error) {
		if int(i) >= len(pk.Enums) {
			return "", fmt.Errorf("AvailableCommands: there is no enum %d", i)
		}
		var values []string
		for _, v := range pk.Enums[i].ValueIndices {
			if int(v) >= len(pk.EnumValues) {
				return "", fmt.Errorf("AvailableCommands: enum %q has no value %d", pk.Enums[i].Type, v)
			}
			values = append(values, pk.EnumValues[v])
		}
		return list(pk.Enums[i].Type, values), nil
	}
	all := []string{}
	for _, c := range pk.Commands {
		name := c.Name
		if name != strings.ToLower(name) {
			return nil, fmt.Errorf("AvailableCommands: %q is not in lower case", name)
		}
		if c.AliasesOffset != 0xffffffff {
			var err error
			if name, err = fixed(c.AliasesOffset); err != nil {
				return nil, err
			}
		}
		for _, o := range c.Overloads {
			line := name
			for _, p := range o.Parameters {
				kind, i := strconv.Itoa(int(p.Type&0xfffff)), p.Type&0xfffff
				if p.Type&protocol.CommandArgSoftEnum != 0 {
					if int(i) >= len(pk.DynamicEnums) {
						return nil, fmt.Errorf("AvailableCommands: there is no dynamic enum %d", i)
					}
					kind = list(pk.DynamicEnums[i].Type, pk.DynamicEnums[i].Values)
				} else if p.Type&protocol.CommandArgEnum != 0 {
					var err error
					if kind, err = fixed(i); err != nil {
						return nil, err
					}
				}
				if p.Optional {
					line += " [" + p.Name + ": " + kind + "]"
				} else {
					line += " (" + p.Name + ": " + kind + ")"
				}
			}
			all = append(all, line)
		}
	}
	return all, nil
}

func (b *bot) swing(source uint8) {
	b.send(&packet.Animate{ActionType: packet.AnimateActionSwingArm, EntityRuntimeID: b.self, SwingSource: source})
}

// breakBlock mines the way a client does if the server is authoritative: the start and the predicted end travel as
// block actions of PlayerAuthInput, with nothing in between. Creative players do it all in one tick.
func (b *bot) breakBlock(pos protocol.BlockPos, ticks int) {
	const top = 1
	act := func(pk *packet.PlayerAuthInput, actions ...int32) {
		list, _ := pk.BlockActions.Value()
		for _, a := range actions {
			list = append(list, protocol.PlayerBlockAction{Action: a, BlockPos: pos, Face: top})
		}
		pk.BlockActions = protocol.Option(list)
		pk.InputData.Set(packet.InputFlagPerformBlockActions)
	}
	finish := func(pk *packet.PlayerAuthInput) {
		act(pk, protocol.PlayerActionPredictDestroyBlock)
		item := b.win.items[place{0, uint32(b.held)}]
		if item.Stack.Count == 0 {
			return
		}
		// The bot does not know which items wear out, so it predicts that the durability stays the same.
		damage, _ := item.Stack.NBTData["Damage"].(int32)
		b.request -= 2
		pk.ItemStackRequest = protocol.Option(protocol.ItemStackRequest{RequestID: b.request, Actions: []protocol.StackRequestAction{
			&protocol.MineBlockStackRequestAction{HotbarSlot: int32(b.held), PredictedDurability: damage, StackNetworkID: item.StackNetworkID},
		}})
		pk.InputData.Set(packet.InputFlagPerformItemStackRequest)
	}
	b.queue = append(b.queue, func(pk *packet.PlayerAuthInput) {
		b.swing(packet.AnimateSwingSourceMine)
		act(pk, protocol.PlayerActionStartBreak)
		if ticks <= 0 {
			act(pk, protocol.PlayerActionCreativePlayerDestroyBlock)
			finish(pk)
		}
	})
	for i := 1; i <= ticks; i++ {
		if i < ticks {
			b.queue = append(b.queue, func(*packet.PlayerAuthInput) {})
		} else {
			b.queue = append(b.queue, finish)
		}
	}
	b.queue = append(b.queue, func(pk *packet.PlayerAuthInput) { act(pk, protocol.PlayerActionAbortBreak) })
}

// place clicks a face of a block with the held item. Unlike breaking, this still uses packets of its own, sent just
// before the input of the tick.
func (b *bot) place(pos protocol.BlockPos, face int32) error {
	if face < 0 || face > 5 {
		return errors.New("expected a face from 0 to 5: down, up, north, south, west, east")
	}
	clicked, loaded := b.terrain.block(pos.X(), pos.Y(), pos.Z(), 0)
	if !loaded {
		return errors.New("the block is not loaded")
	}
	axis, side := []int{1, 1, 2, 2, 0, 0}[face], face&1
	result, point := pos, mgl32.Vec3{0.5, 0.5, 0.5}
	result[axis] += side*2 - 1
	point[axis] = float32(side)
	b.queue = append(b.queue, func(pk *packet.PlayerAuthInput) {
		b.send(&packet.PlayerAction{EntityRuntimeID: b.self, ActionType: protocol.PlayerActionStartItemUseOn, BlockPosition: pos, ResultPosition: result, BlockFace: face})
		b.swing(packet.AnimateSwingSourceBuild)
		b.send(&packet.InventoryTransaction{TransactionData: &protocol.UseItemTransactionData{
			ActionType: protocol.UseItemActionClickBlock, TriggerType: protocol.TriggerTypePlayerInput,
			BlockPosition: pos, BlockFace: face, HotBarSlot: int32(b.held), HeldItem: b.win.items[place{0, uint32(b.held)}],
			Position: pk.Position, ClickedPosition: point, BlockRuntimeID: b.terrain.networkID(clicked),
			ClientPrediction: protocol.ClientPredictionSuccess,
		}})
		b.send(&packet.PlayerAction{EntityRuntimeID: b.self, ActionType: protocol.PlayerActionStopItemUseOn, BlockPosition: result})
	})
	return nil
}
