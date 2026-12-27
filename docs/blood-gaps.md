# Gaps and bugs in Blood

Things this project had to work around. Nothing here has been reported to Blood.

| Blood | Gap | What we do |
|---|---|---|
| 0.0.25 | No loader for `--emit dylib` images in `std` or the official packages | Call `dlopen` and `dlsym` through an `extern service`, with one `@indirect` call into the image. This needs `std.Unsafe` |
| 0.0.25 | A trap can't be caught, so one bad index ends the whole server | Checked readers for everything that comes from a client |
| 0.0.25 | A `Copy` struct that holds a view, such as `std.bytes.Reader`, can't be passed `mut` through a callback (`cannot_mutate_immutable_borrow`), although a struct that owns its bytes can | Generated readers use plain loops |
| 0.0.25 | `blood build --emit dylib --state-type T` checks everything again on every build, changed or not: 1.5 to 2 s here, against 0.3 s without the flag | Build without it, and ask the new code whether it fits the running state (`std.hot.try_box_claim`) |
| 0.0.25 | An edit inside an `impl` makes the next build stage the whole program again (`fallback_full_stage` in `--self-profile`, 0.4 s here). The same edit in a plain function doesn't | A game's `on` calls a plain function |
| 0.0.25 | Workspaces refuse `../` members and symlinks, so two of them can't share a package | `gen` and the packet tests copy what they need to `.cache` |
| 0.0.25 | No range patterns in `match`, array lengths can't be constants, and an enum's number can't be read | Written out where needed |
