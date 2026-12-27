# Gaps and bugs in Blood

Things this project had to work around. Nothing here has been reported to Blood.

| Blood | Gap | What we do |
|---|---|---|
| 0.0.25 | No loader for `--emit dylib` images in `std` or the official packages | Call `dlopen` and `dlsym` through an `extern service`, with one `@indirect` call into the image. This needs `std.Unsafe` |
| 0.0.25 | A trap can't be caught, so one bad index ends the whole server | Checked readers for everything that comes from a client |
| 0.0.25 | A `Copy` struct that holds a view, such as `std.bytes.Reader`, can't be passed `mut` through a callback (`cannot_mutate_immutable_borrow`), although a struct that owns its bytes can | Generated readers use plain loops |
| 0.0.25 | `blood build --emit dylib --state-type T` checks everything again on every build, changed or not: 1.5 to 2 s here, against 0.3 s without the flag | Build without it, and ask the new code whether it fits the running state (`std.hot.try_box_claim`) |
| 0.0.25 | A trait method can't call into a loaded library: it can't ask for `std.Unsafe`, and `fn` values and `@export` functions are refused there too | The live reload host can't keep the server and call only the game, which would build about twice as fast (0.5 s instead of 1 s). The whole server is built again instead |
| 0.0.25 | An edit inside an `impl` makes the next build stage the whole program again (`fallback_full_stage` in `--self-profile`, 0.4 s here). The same edit in a plain function doesn't | A game's `on` calls a plain function |
| 0.0.25 | Workspaces refuse `../` members and symlinks, so two of them can't share a package | `gen` and the packet tests copy what they need to `.cache` |
| 0.0.25 | No range patterns in `match`, array lengths can't be constants, and an enum's number can't be read | Written out where needed |
| 0.0.25 | `std.sys.Net` can't tell the address of an accepted socket or its own, and can't set the receive buffer size | The answer to a client lists configured addresses; raise `net.core.rmem_default` on a busy server |
| 0.0.25 | `std.sys.Net` has no multicast options | What goes to the local network leaves by the default route only |
| 0.0.25 | `std.VecDeque` gives no mutable access to its elements | A `Vec` where elements change |
| 0.0.25 | `x()??` before another match arm is read as the `??` operator, and the error points at the next arm | A `let` first |
| 0.0.25 | A struct field default whose type leads back to the struct is refused (`unsupported construct: field_default`) | Plain lists on the struct |
| 0.0.25 | An `@inline` function that takes a closure is refused when several places call it (`rejected block_expand`) | No `@inline` there |
| 0.0.25 | `impl Ord` needs an `unordered` that the docs don't mention | Written out |
| 0.0.25 | A build stops any other build in the same checkout (`source was superseded by a newer owner`) | Tests build first and run together afterwards |
| 0.0.25 | An enum's payload can't be changed in place | Take the value out, build the new one |
| 0.0.25 | `dbg` inside a test is refused (`unsupported construct: def_kind`) | Print, or compare strings |
| 0.0.25 | A tuple can't be a field's default value | Two fields |
| 0.0.25 | `priv` functions of the same name in two files of a namespace are refused | Different names |
| 0.0.25 | Slices have no `filter` or `contains` | Copy to a `Vec`, or a loop |
| 0.0.25 | A closure can't move a captured value into a call | `.clone()` |
| 0.0.25 | A function that calls itself from inside a closure it passes on gets through `blood check`, but building fails (`[solve] unsupported link: bad_callback`) | No closure on that path |
| 0.0.25 | A catch-all arm over several error types can't print the error | One arm for each |
| 0.0.25 | `Map.for_each` doesn't pass on a failure from its closure | Keep the first error in a variable |
| 0.0.25 | `--symbols` crashes clang | `--export-rt`, which keeps the symbols |
| 0.0.25 | A library can't provide layers, and `http` needs `.Process` and `.Scheduler` | The game grants them |
| 0.0.25 | No public AES block or CFB8. `std.crypto` uses the processor's AES instructions, but only inside GCM, whose counter blocks can't stand in for CFB8's. `@intrinsic` is refused outside `std`, so the only other way is C, which needs `std.Unsafe` | Our own with `std.simd`: 16 blocks at once from their bits, constant-time. Up to three connections alone, and every key schedule, use tables, which isn't. The instructions would be several times faster still |
| 0.0.25 | `@target_feature` is refused outside `std`, so a program can't have an AVX-512 version of a function beside the normal one, although `std.cpu` can tell whether it would run | One version for the whole build, which `BLOOD_CPU` picks |
| 0.0.25 | With `BLOOD_CPU=generic`, `std.simd.u8x32.swizzle` becomes a long loop over all lanes, even if the order is a constant | Encryption for many players is slower there than with tables. `x86-64-v2` is old enough for any processor of the last 15 years and doesn't have this |
| 0.0.25 | `par_map` workers can't capture function values, and `fn` parameters can't have defaults | Data instead of a function, or one thread |
| 0.0.25 | `blood test` stops with "trap 7" and no reason when a heavy test runs in the VM | `--engine native` |
| 0.0.25 | `if a { name.clone() } else { f() }` is sometimes refused as not owned, although both sides are | A `match`, or an early `return` |
