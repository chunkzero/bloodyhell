package main

import (
	"errors"
	"fmt"
	"maps"
	"slices"
	"strconv"
	"strings"

	"github.com/sandertv/gophertunnel/minecraft/protocol"
	"github.com/sandertv/gophertunnel/minecraft/protocol/packet"
)

// place is a slot as the inventory packets name it.
type place struct{ window, slot uint32 }

// screen is the window that is open. The player's own has window 0.
type screen struct {
	window  uint32
	kind    byte
	session uint64
	open    bool
}

// windows holds what the client shows. Changes the player makes are shown at once and undone if the server says no.
type windows struct {
	items    map[place]protocol.ItemInstance
	now      screen
	undo     map[int32]map[place]protocol.ItemInstance
	creative []protocol.CreativeItem
	recipes  map[uint32]protocol.ItemStack
}

const (
	windowOffhand = 119
	windowArmor   = 120
	windowUI      = 124
)

// slot reads a place such as own/3, armor/0, offhand, cursor, grid/28 or window/5, and says how requests name it.
func (b *bot) slot(name string) (place, byte, error) {
	kind, index, _ := strings.Cut(name, "/")
	n, _ := strconv.Atoi(index)
	switch kind {
	case "own":
		if n < 9 {
			return place{0, uint32(n)}, protocol.ContainerHotBar, nil
		}
		return place{0, uint32(n)}, protocol.ContainerInventory, nil
	case "armor":
		return place{windowArmor, uint32(n)}, protocol.ContainerArmor, nil
	case "offhand":
		return place{windowOffhand, 0}, protocol.ContainerOffhand, nil
	case "cursor":
		return place{windowUI, 0}, protocol.ContainerCursor, nil
	case "grid":
		return place{windowUI, uint32(n)}, protocol.ContainerCraftingInput, nil
	case "window":
		if b.win.now.window == 0 {
			return place{}, 0, errors.New("no window is open")
		}
		container := byte(protocol.ContainerVirtualContainer)
		switch b.win.now.kind {
		case protocol.ContainerTypeFurnace:
			container = []byte{protocol.ContainerFurnaceIngredient, protocol.ContainerFurnaceFuel, protocol.ContainerFurnaceResult}[n%3]
		case protocol.ContainerTypeBrewingStand:
			container = []byte{protocol.ContainerBrewingStandInput, protocol.ContainerBrewingStandResult, protocol.ContainerBrewingStandResult,
				protocol.ContainerBrewingStandResult, protocol.ContainerBrewingStandFuel}[n%5]
		}
		return place{b.win.now.window, uint32(n)}, container, nil
	}
	return place{}, 0, fmt.Errorf("no slot is called %s", name)
}

func (b *bot) show(item protocol.ItemInstance) string {
	if item.Stack.Count == 0 || item.Stack.NetworkID == 0 {
		return ""
	}
	name := fmt.Sprintf("%d %s", item.Stack.Count, b.items[item.Stack.NetworkID])
	if len(item.Stack.NBTData) > 0 {
		name += fmt.Sprintf(" %v", item.Stack.NBTData)
	}
	return name
}

// set checks what the server puts into a slot.
func (b *bot) set(at place, item protocol.ItemInstance) {
	if full := item.Stack.Count > 0 && item.Stack.NetworkID != 0; full && item.StackNetworkID <= 0 {
		warn("the stack in slot %d of window %d has no id, so it can't be moved", at.slot, at.window)
	} else if full && b.items[item.Stack.NetworkID] == "" {
		warn("unknown item %d in slot %d of window %d", item.Stack.NetworkID, at.slot, at.window)
	}
	if at.window != 0 && at.window < 100 && at.window != b.win.now.window {
		warn("slot %d of window %d, which is not open", at.slot, at.window)
	}
	b.win.items[at] = item
}

func (b *bot) leave() {
	for at := range b.win.items {
		if at.window == b.win.now.window && at.window != 0 {
			delete(b.win.items, at)
		}
	}
	b.win.now = screen{}
}

// window handles the packets about inventories and says whether it was one.
func (b *bot) window(pk packet.Packet) bool {
	switch pk := pk.(type) {
	case *packet.InventoryContent:
		for i, item := range pk.Content {
			b.set(place{pk.WindowID, uint32(i)}, item)
		}
		emit("content", fields{"window": pk.WindowID, "size": len(pk.Content)})
	case *packet.InventorySlot:
		at := place{pk.WindowID, pk.Slot}
		before := b.show(b.win.items[at])
		b.set(at, pk.NewItem)
		event := "slot"
		if before == b.show(pk.NewItem) {
			event = "slot_confirmed"
		}
		emit(event, fields{"window": pk.WindowID, "slot": pk.Slot, "item": b.show(pk.NewItem), "before": before})
	case *packet.ContainerOpen:
		if b.win.now.open {
			warn("window %d opened over another one, which crashes the real client", pk.WindowID)
		}
		b.win.now = screen{window: uint32(pk.WindowID), kind: pk.ContainerType, open: true}
		emit("opened", fields{"window": pk.WindowID, "kind": int8(pk.ContainerType)})
	case *packet.VirtualContainerOpen:
		if b.win.now.open || pk.SessionID == 0 || len(pk.Content) < 1 || len(pk.Content) > 54 || len(pk.Title) > 256 {
			warn("the client can't show virtual container %d with %d slots", pk.SessionID, len(pk.Content))
		}
		b.win.now = screen{window: uint32(pk.WindowID), kind: protocol.ContainerTypeVirtualContainer, session: pk.SessionID, open: true}
		for i, item := range pk.Content {
			b.set(place{uint32(pk.WindowID), uint32(i)}, item)
		}
		emit("opened", fields{"window": pk.WindowID, "kind": "virtual", "title": pk.Title, "size": len(pk.Content)})
	case *packet.ContainerClose:
		if pk.ServerSide {
			b.send(&packet.ContainerClose{WindowID: pk.WindowID, ContainerType: pk.ContainerType})
			b.leave()
		}
		emit("closed", fields{"window": pk.WindowID, "byServer": pk.ServerSide})
	case *packet.VirtualContainerClose:
		switch {
		case pk.Kind == packet.VirtualContainerCloseKindRequest && pk.SessionID == b.win.now.session:
			b.send(&packet.VirtualContainerClose{SessionID: pk.SessionID, Kind: packet.VirtualContainerCloseKindClosed, Cause: packet.VirtualContainerCloseCauseServerRequested})
			b.leave()
			emit("closed", fields{"session": pk.SessionID, "byServer": true})
		case pk.Kind == packet.VirtualContainerCloseKindConfirmed:
			emit("closed", fields{"session": pk.SessionID, "byServer": false})
		default:
			warn("virtual container %d is not open", pk.SessionID)
		}
	case *packet.ContainerSetData:
		emit("window_data", fields{"window": pk.WindowID, "property": pk.Key, "value": pk.Value})
	case *packet.CreativeContent:
		seen := map[uint32]bool{}
		for _, item := range pk.Items {
			if seen[item.CreativeItemNetworkID] || item.CreativeItemNetworkID == 0 || int(item.GroupIndex) >= len(pk.Groups) || b.items[item.Item.NetworkID] == "" {
				warn("creative item %d is a duplicate, has no group, or is unknown", item.CreativeItemNetworkID)
			}
			seen[item.CreativeItemNetworkID] = true
		}
		b.win.creative = pk.Items
		emit("creative", fields{"items": len(pk.Items), "groups": len(pk.Groups)})
	case *packet.CraftingData:
		b.win.recipes = map[uint32]protocol.ItemStack{}
		for _, r := range pk.ShapedRecipes {
			if len(r.Input) != int(r.Width*r.Height) || r.Block == "" {
				warn("recipe %s has %d items for %d by %d, or no block", r.RecipeID, len(r.Input), r.Width, r.Height)
			}
			b.win.recipes[r.RecipeNetworkID] = r.Output[0]
		}
		for _, r := range pk.ShapelessRecipes {
			b.win.recipes[r.RecipeNetworkID] = r.Output[0]
		}
		if len(b.win.recipes) != len(pk.ShapedRecipes)+len(pk.ShapelessRecipes) || b.win.recipes[0].Count != 0 {
			warn("recipes share a number or have none")
		}
		emit("recipes", fields{"count": len(b.win.recipes)})
	case *packet.ItemStackResponse:
		for _, r := range pk.Responses {
			b.answer(r)
		}
	default:
		return false
	}
	return true
}

// answer takes the outcome of a request: the server's names for the stacks, or a no that undoes it.
func (b *bot) answer(r protocol.ItemStackResponse) {
	old, known := b.win.undo[r.RequestID]
	if !known {
		return // Of a broken block.
	}
	delete(b.win.undo, r.RequestID)
	if r.Status != protocol.ItemStackResponseStatusOK {
		maps.Copy(b.win.items, old)
		emit("request", fields{"id": r.RequestID, "ok": false})
		return
	}
	for _, c := range r.ContainerInfo {
		for _, s := range c.SlotInfo {
			at := place{b.win.now.window, uint32(s.Slot)}
			switch c.Container.ContainerID {
			case protocol.ContainerHotBar, protocol.ContainerInventory, protocol.ContainerCombinedHotBarAndInventory:
				at.window = 0
			case protocol.ContainerArmor:
				at.window = windowArmor
			case protocol.ContainerOffhand:
				at = place{windowOffhand, 0}
			case protocol.ContainerCursor, protocol.ContainerCraftingInput:
				at.window = windowUI
			}
			item, touched := b.win.items[at]
			if _, asked := old[at]; !touched || !asked {
				warn("the answer to request %d names slot %v, which it did not touch", r.RequestID, at)
				continue
			}
			if item.StackNetworkID != r.RequestID {
				continue // Changed again since.
			}
			if item.Stack.Count != uint16(s.Count) {
				warn("the client guessed %d in slot %v, the server says %d", item.Stack.Count, at, s.Count)
			}
			item.StackNetworkID, item.Stack.Count = s.StackNetworkID, uint16(s.Count)
			b.win.items[at] = item
		}
	}
	emit("request", fields{"id": r.RequestID, "ok": true})
}

// change notes the old item of a slot and shows a new one, named after the request.
func (b *bot) change(at place, item protocol.ItemInstance, count int) {
	if _, noted := b.win.undo[b.request][at]; !noted {
		b.win.undo[b.request][at] = b.win.items[at]
	}
	if item.Stack.Count = uint16(count); count == 0 {
		item = protocol.ItemInstance{}
	}
	item.StackNetworkID = b.request
	b.win.items[at] = item
}

// request sends actions, one for each `take|place|swap|drop|destroy|create|craft ...` between commas.
func (b *bot) ask(rest string) error {
	b.request -= 2
	b.win.undo[b.request] = map[place]protocol.ItemInstance{}
	pk := protocol.ItemStackRequest{RequestID: b.request}
	for _, part := range strings.Split(rest, ",") {
		words := strings.Fields(part)
		if len(words) < 2 {
			return errors.New("expected an action and its slots")
		}
		if words[0] == "create" { // create ENTRY TO COUNT
			entry, _ := strconv.Atoi(words[1])
			at, container, err := b.slot(words[2])
			count, _ := strconv.Atoi(words[3])
			if err != nil || entry < 1 || entry > len(b.win.creative) {
				return errors.New("no such creative item or slot")
			}
			a := &protocol.TakeStackRequestAction{}
			a.Count = byte(count)
			a.Source = protocol.StackRequestSlotInfo{Container: protocol.FullContainerName{ContainerID: protocol.ContainerCreatedOutput}, Slot: 50, StackNetworkID: b.request}
			a.Destination = b.info(at, container)
			pk.Actions = append(pk.Actions, &protocol.CraftCreativeStackRequestAction{CreativeItemNetworkID: b.win.creative[entry-1].CreativeItemNetworkID, NumberOfCrafts: 1},
				&protocol.CraftResultsDeprecatedStackRequestAction{TimesCrafted: 1}, a)
			b.change(at, protocol.ItemInstance{Stack: b.win.creative[entry-1].Item}, int(b.win.items[at].Stack.Count)+count)
			continue
		}
		if words[0] == "craft" { // craft RECIPE TIMES TO FROM...
			recipe, _ := strconv.Atoi(words[1])
			times, _ := strconv.Atoi(words[2])
			made, known := b.win.recipes[uint32(recipe)]
			if !known || times < 1 || len(words) < 5 {
				return errors.New("no such recipe, or nothing to make it from")
			}
			pk.Actions = append(pk.Actions, &protocol.CraftRecipeStackRequestAction{RecipeNetworkID: uint32(recipe), NumberOfCrafts: byte(times)},
				&protocol.CraftResultsDeprecatedStackRequestAction{TimesCrafted: byte(times)})
			for _, name := range words[4:] {
				at, container, err := b.slot(name)
				if err != nil {
					return err
				}
				a := &protocol.ConsumeStackRequestAction{}
				a.Count, a.Source = byte(times), b.info(at, container)
				pk.Actions = append(pk.Actions, a)
				b.change(at, b.win.items[at], int(b.win.items[at].Stack.Count)-times)
			}
			at, container, err := b.slot(words[3])
			if err != nil {
				return err
			}
			a := &protocol.TakeStackRequestAction{}
			a.Count = byte(int(made.Count) * times)
			a.Source = protocol.StackRequestSlotInfo{Container: protocol.FullContainerName{ContainerID: protocol.ContainerCreatedOutput}, Slot: 50, StackNetworkID: b.request}
			a.Destination = b.info(at, container)
			pk.Actions = append(pk.Actions, a)
			b.change(at, protocol.ItemInstance{Stack: made}, int(b.win.items[at].Stack.Count)+int(a.Count))
			continue
		}
		from, container, err := b.slot(words[1])
		if err != nil {
			return err
		}
		source, item := b.info(from, container), b.win.items[from]
		count := int(item.Stack.Count)
		if words[0] == "drop" || words[0] == "destroy" { // drop FROM [COUNT]
			if len(words) > 2 {
				count, _ = strconv.Atoi(words[2])
			}
			if words[0] == "drop" {
				pk.Actions = append(pk.Actions, &protocol.DropStackRequestAction{Count: byte(count), Source: source})
			} else {
				pk.Actions = append(pk.Actions, &protocol.DestroyStackRequestAction{Count: byte(count), Source: source})
			}
			b.change(from, item, int(item.Stack.Count)-count)
			continue
		}
		if len(words) < 3 {
			return errors.New("expected two slots")
		}
		to, container, err := b.slot(words[2]) // take FROM TO [COUNT]
		if err != nil {
			return err
		}
		destination, there := b.info(to, container), b.win.items[to]
		if len(words) > 3 {
			count, _ = strconv.Atoi(words[3])
		}
		switch words[0] {
		case "take":
			a := &protocol.TakeStackRequestAction{}
			a.Count, a.Source, a.Destination = byte(count), source, destination
			pk.Actions = append(pk.Actions, a)
		case "place":
			a := &protocol.PlaceStackRequestAction{}
			a.Count, a.Source, a.Destination = byte(count), source, destination
			pk.Actions = append(pk.Actions, a)
		case "swap":
			pk.Actions = append(pk.Actions, &protocol.SwapStackRequestAction{Source: source, Destination: destination})
			b.change(from, there, int(there.Stack.Count))
			b.change(to, item, int(item.Stack.Count))
			continue
		default:
			return fmt.Errorf("no action is called %s", words[0])
		}
		b.change(from, item, int(item.Stack.Count)-count)
		b.change(to, item, int(there.Stack.Count)+count)
	}
	b.send(&packet.ItemStackRequest{Requests: []protocol.ItemStackRequest{pk}})
	return nil
}

func (b *bot) info(at place, container byte) protocol.StackRequestSlotInfo {
	return protocol.StackRequestSlotInfo{Container: protocol.FullContainerName{ContainerID: container}, Slot: byte(at.slot), StackNetworkID: b.win.items[at].StackNetworkID}
}

// report prints all slots that hold something.
func (b *bot) report() {
	names := map[uint32]string{0: "own", windowArmor: "armor", windowOffhand: "offhand", windowUI: "ui"}
	slots := fields{}
	places := slices.Collect(maps.Keys(b.win.items))
	for _, at := range places {
		name := names[at.window]
		if name == "" {
			name = "window"
		}
		if text := b.show(b.win.items[at]); text != "" {
			slots[fmt.Sprintf("%s/%d", name, at.slot)] = text
		}
	}
	emit("window", fields{"window": b.win.now.window, "slots": slots})
}

func (b *bot) closeWindow() {
	if b.win.now.session != 0 {
		b.send(&packet.VirtualContainerClose{SessionID: b.win.now.session, Kind: packet.VirtualContainerCloseKindClosed, Cause: packet.VirtualContainerCloseCauseUserClosed})
	} else {
		b.send(&packet.ContainerClose{WindowID: byte(b.win.now.window), ContainerType: b.win.now.kind})
	}
	b.leave()
}

// throw is the key that drops what is held, which still goes the way of older versions.
func (b *bot) throw(count uint16) {
	at := place{0, uint32(b.held)}
	before := b.win.items[at]
	after, thrown := before, before
	after.Stack.Count, thrown.Stack.Count = before.Stack.Count-count, count
	if after.Stack.Count == 0 {
		after = protocol.ItemInstance{}
	}
	b.win.items[at] = after
	b.send(&packet.InventoryTransaction{
		Actions: []protocol.InventoryAction{
			{SourceType: protocol.InventoryActionSourceWorld, SourceFlags: protocol.Option[uint32](0), NewItem: thrown},
			{SourceType: protocol.InventoryActionSourceContainer, WindowID: protocol.Option[int8](0), InventorySlot: at.slot, OldItem: before, NewItem: after},
		},
		TransactionData: &protocol.NormalTransactionData{},
	})
}

