package main

import (
	"bytes"
	"encoding/binary"
	"fmt"

	"github.com/df-mc/dragonfly/server/world"
	"github.com/sandertv/gophertunnel/minecraft/nbt"
	"github.com/sandertv/gophertunnel/minecraft/protocol"
	"github.com/sandertv/gophertunnel/minecraft/protocol/packet"
)

// storage holds one layer of a sub chunk. Without indices the whole layer is palette[0].
type storage struct {
	palette []uint32
	indices []uint16
}

func (s *storage) at(i int) uint32 {
	if s.indices == nil {
		return s.palette[0]
	}
	return s.palette[s.indices[i]]
}

func (s *storage) set(i int, block uint32) {
	if s.indices == nil {
		s.indices = make([]uint16, 4096)
	}
	for p, b := range s.palette {
		if b == block {
			s.indices[i] = uint16(p)
			return
		}
	}
	s.palette = append(s.palette, block)
	s.indices[i] = uint16(len(s.palette) - 1)
}

// subChunk is nil until the server delivered it, and has no layers if it is all air.
type subChunk []*storage

type terrain struct {
	hashed    bool
	dimension int32
	ranges    map[int32][2]int32 // Lowest sub chunk and number of sub chunks per dimension.
	columns   map[[2]int32][]subChunk
	actors    map[[3]int32]map[string]any // What the server said about signs, chests and the like.
	biomes    map[[2]int32][]*storage     // For each sub chunk.
	names     map[uint32]string           // Of biomes.
}

func newTerrain() *terrain {
	return &terrain{ranges: map[int32][2]int32{0: {-4, 24}, 1: {0, 8}, 2: {0, 16}}, columns: map[[2]int32][]subChunk{}, biomes: map[[2]int32][]*storage{}, actors: map[[3]int32]map[string]any{}, names: map[uint32]string{}}
}

// resolve turns a block ID as sent over the network into an index in the vanilla palette.
func (t *terrain) resolve(id uint32) (uint32, error) {
	if t.hashed {
		if rid, ok := world.DefaultBlockRegistry.HashToRuntimeID(id); ok {
			return rid, nil
		}
		return 0, fmt.Errorf("unknown block hash %d", id)
	}
	if id >= uint32(world.DefaultBlockRegistry.BlockCount()) {
		return 0, fmt.Errorf("block ID %d is outside the palette", id)
	}
	return id, nil
}

func (t *terrain) networkID(rid uint32) uint32 {
	if t.hashed {
		rid, _ = world.DefaultBlockRegistry.RuntimeIDToHash(rid)
	}
	return rid
}

func locate(x, y, z int32) (column [2]int32, sub int32, index int) {
	return [2]int32{x >> 4, z >> 4}, y >> 4, int((x&15)<<8 | (z&15)<<4 | y&15)
}

func (t *terrain) block(x, y, z int32, layer int) (rid uint32, loaded bool) {
	column, sub, index := locate(x, y, z)
	subs, i := t.columns[column], sub-t.ranges[t.dimension][0]
	if i < 0 || int(i) >= len(subs) || subs[i] == nil {
		return 0, false
	}
	if layer >= len(subs[i]) {
		return world.DefaultBlockRegistry.AirRuntimeID(), true
	}
	return subs[i][layer].at(index), true
}

func (t *terrain) biome(x, y, z int32) string {
	column, sub, index := locate(x, y, z)
	all, i := t.biomes[column], sub-t.ranges[t.dimension][0]
	if i < 0 || int(i) >= len(all) {
		return ""
	}
	id := all[i].at(index)
	if name := t.names[id]; name != "" {
		return name
	}
	return fmt.Sprint(id)
}

func (t *terrain) set(x, y, z int32, layer int, rid uint32) {
	if _, loaded := t.block(x, y, z, layer); !loaded {
		return
	}
	column, sub, index := locate(x, y, z)
	layers := &t.columns[column][sub-t.ranges[t.dimension][0]]
	for len(*layers) <= layer {
		*layers = append(*layers, &storage{palette: []uint32{world.DefaultBlockRegistry.AirRuntimeID()}})
	}
	(*layers)[layer].set(index, rid)
}

// levelChunk stores a chunk column. If the server left out the sub chunks, it returns the number to request.
func (t *terrain) levelChunk(pk *packet.LevelChunk) (request int32, err error) {
	if pk.CacheEnabled || len(pk.BlobHashes) != 0 {
		return 0, fmt.Errorf("blob cache used although the client disabled it")
	}
	bounds, ok := t.ranges[pk.Dimension]
	if !ok || pk.Dimension != t.dimension {
		return 0, fmt.Errorf("chunk is for dimension %d, player is in %d", pk.Dimension, t.dimension)
	}
	if int32(pk.SubChunkCount) > bounds[1] {
		return 0, fmt.Errorf("%d sub chunks do not fit in a dimension with %d", pk.SubChunkCount, bounds[1])
	}
	limit, requestMode := pk.SubChunkLimit.Value()
	if requestMode && pk.SubChunkCount != 0 {
		return 0, fmt.Errorf("both sub chunks and a sub chunk request limit are set")
	}
	subs, buf := make([]subChunk, bounds[1]), bytes.NewBuffer(pk.RawPayload)
	for i := range subs {
		subs[i] = subChunk{}
		if i < int(pk.SubChunkCount) {
			if subs[i], err = t.readSubChunk(buf, bounds[0]+int32(i)); err != nil {
				return 0, fmt.Errorf("sub chunk %d: %w", i, err)
			}
		}
	}
	all := make([]*storage, len(subs))
	for i := range subs {
		biomes, err := readStorage(buf, func(id uint32) (uint32, error) { return id, nil })
		if err != nil || biomes == nil && i == 0 {
			return 0, fmt.Errorf("biomes of sub chunk %d: %v", i, err)
		}
		if all[i] = biomes; biomes == nil { // The same as below.
			all[i] = all[i-1]
		}
		for _, id := range all[i].palette {
			if id >= 1000 && t.names[id] == "" { // Vanilla's are all below.
				return 0, fmt.Errorf("unknown biome %d in sub chunk %d", id, i)
			}
		}
	}
	if border, err := buf.ReadByte(); err != nil || border != 0 {
		return 0, fmt.Errorf("expected 0 border blocks, got %d (%v)", border, err)
	}
	if requestMode && buf.Len() != 0 {
		return 0, fmt.Errorf("%d bytes after the biomes of a chunk without sub chunks", buf.Len())
	}
	if err := t.readBlockEntities(buf, pk.Position.X(), pk.Position.Z()); err != nil {
		return 0, err
	}
	if requestMode {
		// Mojang documents the limit as the highest index to request, dragonfly sends a count. Asking for one
		// sub chunk more than a count is harmless.
		if request = bounds[1]; limit >= 0 {
			request = min(limit+1, bounds[1])
		}
		clear(subs[:request])
	}
	t.columns[pk.Position], t.biomes[pk.Position] = subs, all
	return request, nil
}

// subChunk stores one answer to a sub chunk request and reports if its column is now complete.
func (t *terrain) subChunk(centre protocol.SubChunkPos, e protocol.SubChunkEntry) (complete bool, err error) {
	x, y, z := centre.X()+int32(e.Offset[0]), centre.Y()+int32(e.Offset[1]), centre.Z()+int32(e.Offset[2])
	for _, m := range []struct {
		kind byte
		data protocol.Optional[protocol.HeightMap]
	}{{e.HeightMapType, e.HeightMapData}, {e.RenderHeightMapType, e.RenderHeightMapData}} {
		if _, has := m.data.Value(); has != (m.kind == protocol.HeightMapDataHasData) || m.kind > protocol.HeightMapDataAllCopied {
			return false, fmt.Errorf("height map type %d with data present: %v", m.kind, has)
		}
	}
	payload, _ := e.RawPayload.Value()
	sub := subChunk{}
	switch e.Result {
	case protocol.SubChunkResultSuccessAllAir:
	case protocol.SubChunkResultSuccess:
		buf := bytes.NewBuffer(payload)
		if sub, err = t.readSubChunk(buf, y); err == nil {
			err = t.readBlockEntities(buf, x, z)
		}
		if err != nil {
			return false, err
		}
	default:
		return false, fmt.Errorf("request failed with result %d", e.Result)
	}
	subs, i := t.columns[[2]int32{x, z}], y-t.ranges[t.dimension][0]
	if i < 0 || int(i) >= len(subs) {
		return false, fmt.Errorf("no chunk column was sent for it")
	}
	if subs[i] != nil {
		return false, nil // The client ignores a sub chunk it already has.
	}
	subs[i] = sub
	for _, s := range subs {
		if s == nil {
			return false, nil
		}
	}
	return true, nil
}

func (t *terrain) readSubChunk(buf *bytes.Buffer, y int32) (subChunk, error) {
	version, _ := buf.ReadByte()
	layers, err := buf.ReadByte()
	if err != nil {
		return nil, err
	}
	switch version {
	case 8:
	case 9:
		if got, err := buf.ReadByte(); err != nil || int32(int8(got)) != y {
			return nil, fmt.Errorf("says it is at sub chunk Y %d, expected %d (%v)", int8(got), y, err)
		}
	default:
		return nil, fmt.Errorf("unsupported version %d", version)
	}
	sub := make(subChunk, layers)
	for i := range sub {
		if sub[i], err = readStorage(buf, t.resolve); err != nil {
			return nil, fmt.Errorf("layer %d: %w", i, err)
		} else if sub[i] == nil {
			return nil, fmt.Errorf("layer %d is a copy of nothing", i)
		}
	}
	return sub, nil
}

// readStorage reads a network paletted storage. It returns nil for the marker that repeats the previous storage.
func readStorage(buf *bytes.Buffer, resolve func(uint32) (uint32, error)) (*storage, error) {
	header, err := buf.ReadByte()
	if err != nil {
		return nil, err
	}
	bits := int(header >> 1)
	if header&1 == 0 {
		return nil, fmt.Errorf("storage header %#x is in the disk format", header)
	}
	s, size := &storage{}, int32(1)
	switch bits {
	case 0x7f:
		return nil, nil
	case 0:
	case 1, 2, 3, 4, 5, 6, 8, 16:
		perWord := 32 / bits
		words := buf.Next((4096 + perWord - 1) / perWord * 4)
		if len(words) != (4096+perWord-1)/perWord*4 {
			return nil, fmt.Errorf("block data is cut off")
		}
		s.indices = make([]uint16, 4096)
		for i := range s.indices {
			word := binary.LittleEndian.Uint32(words[i/perWord*4:])
			s.indices[i] = uint16(word >> (i % perWord * bits) & (1<<bits - 1))
		}
		if err := protocol.Varint32(buf, &size); err != nil || size < 1 || size > 4096 {
			return nil, fmt.Errorf("palette size %d (%v)", size, err)
		}
	default:
		return nil, fmt.Errorf("%d bits per block", bits)
	}
	s.palette = make([]uint32, size)
	for i := range s.palette {
		var id int32
		if err := protocol.Varint32(buf, &id); err != nil {
			return nil, fmt.Errorf("palette entry %d: %w", i, err)
		}
		if s.palette[i], err = resolve(uint32(id)); err != nil {
			return nil, err
		}
	}
	for i, p := range s.indices {
		if int32(p) >= size {
			return nil, fmt.Errorf("block %d uses entry %d of a palette of %d", i, p, size)
		}
	}
	return s, nil
}

func (t *terrain) readBlockEntities(buf *bytes.Buffer, chunkX, chunkZ int32) error {
	for buf.Len() > 0 {
		var data map[string]any
		if err := nbt.NewDecoderWithEncoding(buf, nbt.NetworkLittleEndian).Decode(&data); err != nil {
			return fmt.Errorf("block entity: %w", err)
		}
		x, okX := data["x"].(int32)
		z, okZ := data["z"].(int32)
		if !okX || !okZ || x>>4 != chunkX || z>>4 != chunkZ {
			return fmt.Errorf("block entity %v is not in chunk %d %d", data, chunkX, chunkZ)
		}
		y, _ := data["y"].(int32)
		t.actors[[3]int32{x, y, z}] = data
	}
	return nil
}
