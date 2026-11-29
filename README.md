# JAW - JSON Accelerator in Wires

JAW is a hardware generator for extracting fields from JSON on an FPGA.
We tell it which fields to look for, how to represent them, and which
records to keep. It then generates a circuit that turns a stream of JSON
bytes into binary records that other hardware can use.

We designed JAW to be one stage in a larger FPGA pipeline, not a drop-in
replacement for a CPU JSON parser. Our goal is for JAW to keep up with
incoming data so that parsing doesn't become the bottleneck and we
wanted our implementation to be lightweight, so there is plenty of room
on the FPGA board to implement other parts of the pipeline.

## Motivation

We wanted to create a hardware generator that could solve a problem we
could all relate to. After a little bit of thinking we agreed to work on
creating an accelerator that could parse JSON, since we had all worked
with JSON many times before. While it might sound a bit boring to create
an accelerated parser, it is nevertheless something that has a real use
case.

For example, on [Cloudflare Radar](https://radar.cloudflare.com/traffic)
we can see that JSON constitutes a large share of HTTP responses on
Cloudflare's servers worldwide. On the 17th of November, 2026, JSON
constituted `34.7%` of all HTTP responses over the past 3 months. JSON
far surpasses any other kind of MIME type in HTTP responses.
[![Cloudflare Radar HTTP requests by response content type, showing JSON at 35.3%](images/cloudflare-radar.png)](https://radar.cloudflare.com/traffic)

Google have also investigated what operations large datacenters spend a
lot of resources. In the paper
[*Profiling a Warehouse-Scale Computer*](https://ieeexplore.ieee.org/document/7478434/)
(Kanev et al., IEEE Micro 2016) found that **22–27% of CPU cycles** in
Google's fleet were spent on infrastructure operations, including
protocol-buffer management. The authors of the paper identify
serialization and deserialization as promising hardware-acceleration
targets.

## Design

Our design is based on the architecture introduced in
[*SPEAR-JSON*](https://ieeexplore.ieee.org/document/10296352) (Hahn et
al., FPL 2023). The design uses a subset of
[`JSONPath`](https://www.rfc-editor.org/info/rfc9535/) to query JSON
objects. We chose to follow the design of the paper for a number of
reasons:

- **It is a hardware generator**. This design is meant to support
  queries that run for a long period of time. Instead of accepting
  arbitrary `JSONPath` queries, the design takes the query as a
  parameter and generates dedicated HDL tailored to the query.
- **It is minimal**. It strives to create an efficient and small
  implementation that does not use a lot of FPGA resources.
- **It is a part in a larger machinery**. The implementation is meant to
  be used in a larger data pipeline that enables the implementation to
  ingest, parse, and return results. In our design we connect the design
  to our computer using UART.

The paper introduces a design that utilizes the sparsity of JSON to
increase parsing throughput. Essentially it uses a `path encoder` to
find relevant symbols in the JSON file, after which a
`pushdown automata` matches the symbols with whatever `JSONPath` query
the `FPGA` has been synthesized to parse. Consider the example below
where the `JSONPath` query is: `$.(id|user.name)`

![SPEAR-JSON Figure 1 Parser flow](images/SPEAR-JSON-figure-1.png)
Figure 1 from the
[*SPEAR-JSON*](https://ieeexplore.ieee.org/document/10296352) paper.

Instead of considering every character of the JSON equally, we use the
`path encoder` to first find all the symbols of the JSON (the small gray
boxes below the JSON string). Symbols are essentially just structural
characters of JSON like `,`, `}`, `:`, etc. and keys in a JSON. These
symbols are fed to the `pushdown automata`, and the automata compare
them one at a time with the prefix of the query the FPGA has been
synthesized to match. Every time there is a match between a symbol and a
prefix in the query, the `pushdown automata` pushes the prefix to its
stack. In this way the `pushdown automata` can keep track of how much of
a query has been matched on some path.

## Architecture

`Accelerator` is the core of JAW. It takes in JSON bytes and sends back
binary records. We put UART in `AcceleratorTop`, a wrapper around the
core, so `Accelerator` doesn't depend on how the bytes get to it. This
also lets us test the core directly without simulating UART.

The core has three sections, shown in the diagram below:

- `extract` finds the requested fields and fetches their bytes from the
  input buffer.
- `parser` turns those bytes into typed integer and string values.
- `output` assembles the values in configuration order, applies the
  filters, and serializes the response.

```mermaid
---
config:
  layout: elk
  theme: base
  themeVariables:
    lineColor: '#64748b'
    textColor: '#0f172a'
    edgeLabelBackground: '#f8fafc'
  elk:
    mergeEdges: true
---
flowchart LR
    RX[UartRx]

    subgraph CORE[Accelerator]
        subgraph EXTRACT[extract]
            INPUT[InputFIFO] -->|8-byte words| LEXER[Parallel Lexer]
            INPUT -->|8-byte words| BUFFER[(InputBuffer)]
            LEXER --> FIFO[ChannelFifo] --> PDA[PushdownAutomaton]
            PDA -->|Descriptors| LOADER[AttributeLoader]
            BUFFER -->|Stored words| LOADER
        end

        subgraph PARSE[parser]
            UNPACK[Per-channel queue and ChunkToBytes]
            UNPACK --> NUM[NumberParser]
            UNPACK --> STR[StringParser]
        end

        subgraph OUTPUT[output]
            REORDER[Reorder Queue] --> ASSEMBLER[RecordAssembler]
            ASSEMBLER --> FILTER[RecordFilter]
            ASSEMBLER -->|Complete record| SERIALIZER[RecordSerializer]
            FILTER -->|Keep or reject| SERIALIZER
        end

        LOADER -->|Value chunks by channel| UNPACK
        LOADER -->|Result order and end marker| REORDER
        NUM --> ASSEMBLER
        STR --> ASSEMBLER
    end

    RX --> INPUT
    SERIALIZER -->|Outcome byte and optional record| TX[UartTx]

    style CORE fill:#e2e8f0,stroke:#475569,stroke-width:2px,color:#0f172a
    style EXTRACT fill:#eff6ff,stroke:#3b82f6,color:#172554
    style PARSE fill:#f5f3ff,stroke:#8b5cf6,color:#2e1065
    style OUTPUT fill:#ecfdf5,stroke:#10b981,color:#022c22

    classDef extractNode fill:#dbeafe,stroke:#2563eb,color:#172554
    classDef memoryNode fill:#bfdbfe,stroke:#1d4ed8,color:#172554
    classDef parserNode fill:#ede9fe,stroke:#7c3aed,color:#2e1065
    classDef outputNode fill:#d1fae5,stroke:#059669,color:#022c22
    classDef uartNode fill:#334155,stroke:#64748b,color:#ffffff

    class INPUT,LEXER,FIFO,PDA,LOADER extractNode
    class BUFFER memoryNode
    class UNPACK,NUM,STR parserNode
    class REORDER,ASSEMBLER,FILTER,SERIALIZER outputNode
    class RX,TX uartNode
```

#### `extract`

- `InputFIFO` packs the incoming bytes into 8-byte words, adapting the
  byte stream to the wider input of the `Lexer`. The same words are also
  written to the `InputBuffer`, so we can retrieve the original values
  later.
- `Lexer` examines all eight bytes of a word in parallel and can accept
  one word per cycle when unstalled. It carries string and escape state
  across word boundaries, then emits structural characters and
  recognized keys as symbols with their byte positions. Each output
  batch contains up to eight symbols in input order.
- `ChannelFifo` buffers symbols, accepting batches of up to eight from
  the `Lexer` and delivering up to two symbols per cycle to the
  `PushdownAutomaton`. This absorbs bursts of symbols and stalls the
  lexer if there isn't room for its next batch.
- `PushdownAutomaton` uses a stack to keep track of the current path
  through the JSON and compares it with the query the FPGA has been
  synthesized to match. When it finds a matching value, it sends the
  value's location and length to the `AttributeLoader`. It also signals
  the end of a record when it encounters the final `}` of the JSON.
- `InputBuffer` stores the original JSON bytes while the symbols move
  through the pipeline. The `AttributeLoader` reads from this buffer to
  retrieve a matching value without having to reconstruct it from
  symbols.
- `AttributeLoader` uses the location from the `PushdownAutomaton` to
  read the matching value from the `InputBuffer`. It sends the words as
  `ValueChunk`s to a parser channel and puts a `ResultOrderEntry` in the
  reorder queue so we know where to find the result and which field it
  belongs to when reassembling the parsed values in `RecordAssembler`.

#### `parser`

- `ValueParserBank` groups the numeric and string parser channels. Each
  channel has its own queue and `ChunkToBytes`, so the parsers can work
  in parallel.
- `ChunkToBytes` takes the relevant bytes from each `ValueChunk` and
  sends them to the parser one byte at a time.
- `NumberParser` reads a JSON number and produces its parsed components
  and flags. The `RecordAssembler` uses these to check whether the value
  fits the requested integer type.
- `StringParser` decodes the JSON string and sends its bytes, followed
  by a final beat with error flags.

#### `output`

- The reorder queue keeps the field IDs and parser channels in the order
  the loader sent them, together with an end-of-record marker. This
  tells the assembler which result to read next even if another parser
  finishes first.
- `RecordAssembler` reads those results and puts them in fixed-size
  slots in configuration order. It also records each field's status.
- `RecordFilter` checks the assembled record against the configured
  predicates. The record is kept only if all of them pass.
- `RecordSerializer` sends one outcome byte. If the record is kept, it
  follows that byte with the field statuses and payload slots.

#### UART wrapper

- `UartRx` receives the JSON bytes from our computer over UART and
  passes them to `Accelerator`.
- `UartTx` sends the serialized response back to our computer over UART,
  completing the flow.

### Parameterization

Our hardware generator is parameterized using `JsonPathConfig`. This is
where we tell JAW which fields to extract, how to represent them, and
which records to keep. The configuration is compiled into the generated
hardware. JAW supports paths made up of object keys: for example, we
write `$.user.name` as `Seq("user", "name")`. To also query for `$.id`
we would do `Seq(Seq("user", "name"), Seq("id"))`.

| Parameter                         | Explanation                                                                                                                                                                                                                                 |
| --------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `fields`                          | The 1 to 256 fields we want to extract, in output order. Each `FieldSpec` has a path and a type: `Int32` (the default), `Int64`, or `String`. For strings, `stringBytes` sets the capacity in bytes (default: 32).                          |
| `maxDepth`                        | The maximum object-key path depth (default: 8).                                                                                                                                                                                             |
| `filters`                         | Optional predicates on fields we extract. A record is kept only if all predicates pass. Integers support `==`, `<`, `<=`, `>`, and `>=`, while strings support exact equality. A missing or invalid field fails any predicate that uses it. |
| `numericParsers`, `stringParsers` | How many parsers of each kind can work in parallel (default: one each). We only generate parsers for the kinds of fields we extract.                                                                                                        |

For example, suppose we want to extract `id` and `user.name`, and only
keep records whose `id` is exactly `42`. We configure JAW like this:

```scala
val config = JsonPathConfig(
  fields = Seq(
    FieldSpec(Seq("id"), ValueType.Int64),
    FieldSpec(Seq("user", "name"), ValueType.String, stringBytes = 32)
  ),
  filters = Seq(
    FilterSpec(Seq("id"), CompareOp.Eq, IntLit(BigInt(42)))
  )
)
```

JAW returns binary bytes, not JSON or text. We read the first byte to
find out what comes next: `00` means the record was rejected and the
response is finished. `01` means the record was kept and the fixed-size
record follows.

For example, if we send `{"user":{"name":"Ada"},"id":42}` followed by a
newline, JAW sends the following bytes. The `|` marks separate parts of
the response; they are not sent over UART.

```text
01 | 05 | 2a 00 00 00 00 00 00 00 | 03 00 41 64 61 [29 zero bytes]
```

- **`01` - kept.** The `id == 42` filter passed.
- **`05` - field status.** Each field gets two bits, and `01` means the
  field is valid. `id` uses the lowest two bits and `user.name` uses the
  next two. With both fields valid, we get `0000 0101`, or `05` in hex.
- **`2a 00 00 00 00 00 00 00` - ID.** `2a` is 42 in hex. The ID takes
  eight bytes, and we send the least significant byte first
  (little-endian).
- **`03 00 41 64 61` followed by 29 zero bytes - name.** `03 00` is the
  two-byte little-endian length of the string actually found. The next
  three bytes spell `Ada`. We fill the rest of the 32-byte string
  capacity with zeros.

We get `id` before `user.name` because JAW sends the fields in
configuration order, not in the order they appear in the JSON. Every
kept response for this configuration is **44 bytes**: 1 outcome byte + 1
status byte + 8 ID bytes + 2 length bytes + 32 string bytes. There is no
trailing newline. If we change the input to `"id":43`, JAW sends just
`00`, because `id` does not pass the specified filter.

## Running and testing JAW

With Java 17 and `sbt` installed, run `sbt test` from the repository
root for the simulation tests. To test on hardware, connect and power on
a Nexys 4 DDR and run the following with Vivado (we used 2026.1) and
Scala CLI:

```bash
# Generate SystemVerilog from Chisel.
sbt 'runMain GenerateAcceleratorTop'
# Build the FPGA bitstream.
vivado -mode batch -source fpga/create_project.tcl -tclargs build
# Program the board over USB-JTAG.
vivado -mode batch -source fpga/program.tcl
# Run the UART smoke test. Note, you should press the reset button
# before you run this
scala-cli run fpga/TestFpga.scala -- /dev/ttyUSB1
```

Note, press the boards center button to reset the FPGA before running
the smoke tests. Use your board’s UART port if it differs from
`/dev/ttyUSB1`. The smoke test should report `PASS` for all four
requests.

For manual testing, use **115200 baud, 8N1, no flow control**. Send one
JSON object followed by LF, with at most 4,096 bytes including the LF.
Wait for the complete binary reply before sending the next object or the
receiver may drop bytes.

<!-- TODO: Change the but only if it becomes configurable -->

### Golden Model

`AcceleratorGoldenModel` is a plain scala model that functions as the
golden model for JAW. It uses `jackson-core` as a test-only dependency,
and uses the software parser to traverse and find relevant fields of the
input JSON. If a key has multiple matches, the last is kept, just like
in JAW. After the relevant values has been found, a filter checks if the
values match the parameterization and decides whether or not to keep it,
and a serializer converts the result to the binary output described in
[Parameterization](#parameterization). We only use the golden model in
the integration tests defined in `AcceleratorTest`.

### Scala Library

In order to create a better user experience we added a small Scala
library in `client/`. This library can send a JSON object to the board,
take the binary output from JAW and turn it into values. It uses the
same `JsonPathConfig` from which the hardware is generated, guaranteeing
that the client and the generated hardware use the same record layout.

To send one JSON file to a board programmed with the bitstream from `GenerateAcceleratorTop`:

```bash
sbt "client/runMain Main /dev/ttyUSB1 client/record.json"
```
As mentioned in the "Running and testing JAW" paragraph, `/dev/ttyUSB1`
should be changed if your board's UART port differs. If on Windows this
could be the `COM4` port. It is also required that the file holds one
JSON object on a single line of max 4096 bytes, including the line feed.

In this example using the first smoke test request from
`fpga/FpgaTestCases.scala` in `record.json`:

```json
{"sensor":{"status":"ready"},"user":{"id":99,"profile":{"city":"Aarhus"},"name":"Ada"},"id":4294967303}
```

The expected output would then be:

```text
id = 4294967303
user.name = "Ada"
user.profile.city = "Aarhus"
sensor.status = "ready"
```

If a field is not valid it will be shown as `(missing)`, `(invalid)` for
a value of an unexpected type, or `(too large)` if the number is out of
range or the string is too long. 

The same query can be achieved from our own code:

```scala
Using.resource(new SerialTransport("/dev/ttyUSB1")) { transport =>
  val client = new AcceleratorClient(transport, FpgaProfile.config)
  client.query(
    """{"id":4294967303,"user":{"name":"Ada"},"sensor":{"status":"ready"}}"""
  ) match {
    case Kept(values) => println(values)
    case Rejected     => println("rejected by the filters")
    case other        => println(s"no usable reply: $other")
  }
}
```

`Kept` holds one value per field in configuration order. The client
tests run with `sbt client/test` and use a fake serial port, so they
need no board. They check the decoding against the expected replies of
the UART smoke test. As of the handin deadline, we have not yet run the library against the
physical board, so the serial connection itself is untested.

## FPGA Implementation and Performance

<!-- TODO: Lucas: Must add here once Lucas is done -->

## Agile Development

We of courses implemented JAW with an Agile mindset. Every Thursday
after class we had our weekly standups, where we talked about what
tickets we had completed, what was blocking us, and we decided what we
wanted to work on for the next spring. We organized ourselves through
GitHub Projects in a kanban board

![Kanban board on Github Projects](images/kanban-board.png)

### CI

We used GitHub Actions to facilitate continuous integration. We started
with a simple action that ran all chisel tests:

```yaml
jobs:
  test:
    # Shortened
      - name: Run tests
        run: sbt test
```

But we later extended CI to also apply formatting checks and ensuring
that the chisel code could compile to SystemVerilog:

```yaml
jobs:
  test:
    # Shortened
      - name: Check Scala formatting
        run: sbt "scalafmtCheckAll; scalafmtSbtCheck"

      - name: Run tests
        run: sbt test

      - name: Generate top-level Verilog
        run: |
          sbt "runMain GenerateAcceleratorTop"
          test -s generated/AcceleratorTop.sv
```

To make it easier for us to have consistent code formatting, we also
created a Git pre-commit hook, that runs `sbt scalafmtOnly` on the files
that are being committed. Because git does not auto enable pre-commit
hooks, one must enable it manually after clone using:
`git config --local core.hooksPath .githooks`.

### Initial Design Process

We adopted the mindset, **build, deploy, repeat** and in the beginning
of the project we pushed for an MVP. Our first MVP was very simple. It
essentially streamed a simple JSON string stored on chip, and lid an LED
depending on whether or not the JSON contained the key matching a basic
`JSONPath` query. It accepted JSON strings like

```json
{ "temperature": 25, "humidity": 60 }
```

We very quickly designed, synthesized, implemented and ran the first MVP
on the FPGA board. When we had accomplished the first *M*VP we moved on
to a MVP 2. This MVP had UART support, so we could stream arbitrarily
large JSON files to the FPGA board, and the board would reply back with
value matching the configured `JSONPath` query. We also extended our
support for more complex `JSONPath` queries such that we could also
detect keys in nested objects like:

```json
{"system":{"board":"Nexys 4 DDR","location":"lab bench","firmware":{"version":"1.2.3","build":20261027},"sensors":[{"name":"humidity","value":60},{"name":"pressure","value":1013},{"temperature":"twenty-five degrees"}],"notes":"UART streaming JSON test with nested objects, an array, and a sufficiently long message to cross many eight-byte blocks"},"enabled":true}     
```

Once we had completed the MVP 2 and made it run on the FPGA board, we
proceeded to implement the final version of JAW. This version is the one
described above and the one used in the SPEAR paper. We started
constructing the `extract` modules and kept the original output format
that is on matches the original bytes were sent back over UART. Once we
had implemented the `extract` module, we implemented the `parse` and
`output` modules to complete the design.

# AI and LLM Usage

We used LLM and coding harnesses to assist us in the development of JAW.
We primarily focus on the architecture of JAW and created implementation
plans. We then made agents create an implementation of our architecture
plan, and we iterated over the generated code many times together with
the agent, so the end result was efficient and was an implementation of
what we required. We adopted this approach to try and learn the future
of chip design, where agents increasingly will write the code for us,
and the chip designers must be critic and validate the generated code.

We also used LLMs and agents to assists us in writing and creating this
README and the finale presentation. All text the LLMs have generated has
been thoroughly read through, validated and sometimes altered to make
sure it convey the meaning we intended.
