# Gaps and bugs in Blood

Things this project had to work around. Nothing here has been reported to Blood.

| Blood | Gap | What we do |
|---|---|---|
| 0.0.25 | No loader for `--emit dylib` images in `std` or the official packages | Call `dlopen` and `dlsym` through an `extern service`, with one `@indirect` call into the image. This needs `std.Unsafe` |
| 0.0.25 | A trap can't be caught, so one bad index ends the whole server | Checked readers for everything that comes from a client |
| 0.0.25 | A `Copy` struct that holds a view, such as `std.bytes.Reader`, can't be passed `mut` through a callback (`cannot_mutate_immutable_borrow`), although a struct that owns its bytes can | Generated readers use plain loops |
| 0.0.25 | `blood build --emit dylib --state-type T` checks everything again on every build, changed or not: 1.5 to 2 s here, against 0.3 s without the flag | Build without it, and ask the new code whether it fits the running state (`std.hot.try_box_claim`) |
