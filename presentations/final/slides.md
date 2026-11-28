---
theme: default
colorSchema: light
title: JAW
layout: cover
---

# JAW - JSON Accelerator in Wires

---

# Why JSON

<div class="grid grid-cols-[1fr_1.65fr] items-center gap-8 mt-12">
<div>

- JSON is one of the most common HTTP response formats.
- Everybody knows what JSON is.
- It is relatable.

</div>
<div>

<div style="width:520px;height:287.3px;">
  <iframe class="cf-radar-embed" width="800" height="442" src="https://radar.cloudflare.com/embed/TrafficContentTypeXY?theme=light&dateRange=28d&ref=%2Ftraffic" title="Cloudflare Radar - Content type" loading="eager" scrolling="no" style="display:block;border:0;max-width:none;transform:scale(0.65);transform-origin:top left;"></iframe>
</div>

<div class="text-right text-sm"><a href="https://radar.cloudflare.com/traffic" target="_blank" rel="noopener">Cloudflare Radar · live data ↗</a></div>

</div>
</div>

---

# What We Build

- Chisel generator for FPGA JSON extraction
- Build-time fields, types, and filters
- JSON bytes → typed binary records
- One stage in a hardware pipeline
- Parse JSON at line rate

<div class="grid grid-cols-[1fr_auto_1fr_auto_1fr] items-center gap-3 mt-7">
  <div class="h-44 rounded-lg border border-slate-200 bg-slate-50 p-4">
    <div class="font-semibold mb-3">JSON input</div>
    <pre class="!m-0 text-sm leading-relaxed">{
  "user": {<span class="text-emerald-700 font-semibold">"name": "Ada"</span>},
  <span class="text-blue-700 font-semibold">"id": 42</span>,
  "sensor": {"status": "ready"}
}</pre>
  </div>
  <span aria-hidden="true" class="text-2xl text-slate-400">→</span>
  <div class="h-44 rounded-lg border border-slate-200 bg-slate-50 p-4">
    <div class="font-semibold mb-3">JAW extracts</div>
    <pre class="!m-0 text-sm leading-relaxed"><span class="text-blue-700 font-semibold">$.id</span>        → Int64
<span class="text-emerald-700 font-semibold">$.user.name</span> → String</pre>
  </div>
  <span aria-hidden="true" class="text-2xl text-slate-400">→</span>
  <div class="h-44 rounded-lg border border-slate-200 bg-slate-50 p-4">
    <div class="font-semibold mb-3">Binary record</div>
    <pre class="!m-0 text-sm leading-relaxed">01 05
<span class="text-blue-700 font-semibold">2a 00 00 00 00 00 00 00</span>
<span class="text-emerald-700 font-semibold">03 00 41 64 61 …</span></pre>
  </div>
</div>

---

# Design

- Based on [**SPEAR-JSON**](https://doi.org/10.1109/FPL60245.2023.00034)
- Streaming Parser. Not a DOM-style parsing which requires more complex
  recursion. 
- Utilize the SPARSE nature of JSON. 
- Uses a `Lexer` and a `Pushdown Automata` with different levels of
  parallelism. 

<figure class="m-0 mt-8">
  <img class="block w-full" src="/spear-json-figure-1.png" alt="SPEAR-JSON parser flow: a sparse symbol stream drives matches for the top-level id and nested user.name">
  <figcaption class="mt-3 text-sm text-slate-600">
    Gray: emitted symbols. Green: matched paths.<br>
    Hahn, Wildermann, and Teich. <a href="https://doi.org/10.1109/FPL60245.2023.00034">SPEAR-JSON: Selective parsing of JSON to enable accelerated stream processing on FPGAs</a>. FPL 2023, Fig. 1.
  </figcaption>
</figure>

---

# System Architecture

<div class="absolute inset-x-14 top-1/2 -translate-y-1/2">

- `extract` finds configured paths and fetches raw values.
- `parser` converts raw values to integers or strings.
- `output` assembles, filters, and serializes binary records.

<div class="mt-6">

```mermaid
---
config:
  layout: elk
  theme: base
  themeVariables:
    fontSize: '30px'
    lineColor: '#64748b'
    textColor: '#0f172a'
    edgeLabelBackground: '#f8fafc'
  flowchart:
    nodeSpacing: 16
    rankSpacing: 22
    padding: 8
  elk:
    mergeEdges: true
---
flowchart LR
    RX[UartRx]

    subgraph CORE[Accelerator]
        subgraph EXTRACT[extract]
            INPUT[Input<br/>FIFO] --> LEXER[Parallel<br/>Lexer]
            INPUT --> BUFFER[(InputBuffer)]
            LEXER --> FIFO[Channel<br/>FIFO] --> PDA[PDA]
            PDA --> LOADER[Attribute<br/>Loader]
            BUFFER --> LOADER
        end

        subgraph PARSE[parser]
            UNPACK[Queue +<br/>ChunkToBytes]
            UNPACK --> NUM[Number<br/>Parser]
            UNPACK --> STR[String<br/>Parser]
        end

        subgraph OUTPUT[output]
            REORDER[Reorder<br/>Queue] --> ASSEMBLER[Record<br/>Assembler]
            ASSEMBLER --> FILTER[Record<br/>Filter]
            ASSEMBLER --> SERIALIZER[Record<br/>Serializer]
            FILTER --> SERIALIZER
        end

        LOADER -->|Values| UNPACK
        LOADER -->|Order| REORDER
        NUM --> ASSEMBLER
        STR --> ASSEMBLER
    end

    RX --> INPUT
    SERIALIZER --> TX[UartTx]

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

</div>
</div>

---

# Design Process: From LED to Typed Records

---

# FPGA Resource Usage and Timing

---

# Core Latency and Throughput vs. UART Speed

---

# Live FPGA Demo

---

# Takeaways
