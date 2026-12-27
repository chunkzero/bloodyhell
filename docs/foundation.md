# Foundation

What was proved before the library was built on it. Measured on 2026-12-27 with Blood 0.0.25, Linux x86-64, 16 cores, on a program of about 90 lines. These times say nothing yet about a large one.

## Networking

`std.sys.Net` has UDP (`bind`, `send_to`, `recv_from`) as well as TCP. A non-blocking UDP socket in Blood answered a Python client. No C and no unsafe code were needed.

## Reloading code while the server runs

It works. A small host program keeps the process and the state. The library and the game are built into a `dylib`, which the host loads again after a change.

| Step | Time |
|---|---|
| `blood check` after a one-line edit | 0.02 to 0.08 s |
| Build the `dylib` with `--dev` after a one-line edit | 0.53 to 0.67 s |
| `dlopen` and `dlsym` | 0.15 to 0.27 ms |

The socket, heap strings, a `Vec` and a `Map` made by the old code were read by the new code in the same process.

What this asks of the design:

- **State is data.** `std.hot` refuses stored functions, because they point into the image that made them. Games answer events by `match`, not by registering callbacks, and timers hold values.
- **Old images stay loaded.** State may still point at their constants, so each reload costs their size in memory (1.2 MB here).
- **A changed state type can't be reloaded.** `std.hot` refuses it with a trap, which ends the process. The host has to compare the `.state-abi.json` files before it loads an image, and keep the old code if they differ.
- **A trap ends the server.** An index out of bounds or an integer overflow can't be caught. Anything that reads bytes from a client has to use the checked readers and fail with a typed error.
