# Requests from the GUI (0.7.0) to the SDK and the Core

Nothing here blocks the panel: where data is missing it says so and invents nothing. Ordered by how much it would help.

| # | What | Why, and on which screen | What the panel does until then |
|---|---|---|---|
| 1 | Texts as a key plus arguments (as `alerts` already do) for evidence, causes, advice, action impacts, refusals and `unavailable` reasons | Diagnostics, action dialog, every "no data" place. They arrive as English sentences | `logic/Said` recognises the known sentences and says them in Ukrainian with the server's numbers; others are shown as they came, marked as the server's words. A changed sentence falls back to English |
| 2 | A schema of the incident parts | Diagnostics, incidents | Shown as a plain list of names and values |
| 3 | The full list of round classes, reasons and outcomes | Regions, rounds | Unknown codes are shown as they are |
| 4 | The dimension of a thread's region in `ThreadSample` (the Core sends `regionDim`) | Tasks, threads. Region numbers repeat between dimensions | Only the number is shown |
| 5 | One unit for `MachineTop.msPerTick` | Machines, cost. On a real Core rows by type and mod come in `ms/s` of MAIN, rows by area per tick | The panel reads `Measure.unit()` and divides `ms/s` by 20 |
| 6 | A mark for region sides that reach the border of the world | Regions, map. A real Core sends ±1 875 000 chunks | Sides beyond 100 000 chunks count as open (`logic/Bounds`) |
| 7 | The block type beside each machine reference of a map cell | Map, "Machines here" | Named from the client's own world when the chunk is loaded, otherwise "Machine x y z" |
| 8 | An error code of its own for "warming, ask again" | Machines, cost | Recognised by the message starting with `warming` |

## Not checked against a real server

No Core with protocol v3 was available. The map, world objects, tasks, settings and the block view were checked against the
demo and against the SDK's `FakeCoreServer`. Checked on a real Core: 47.4.611 with protocol v1.
