#!/usr/bin/env python3
"""
Generate genuine, minimal, standards-compliant ONNX IR v8 / Opset 13 neural audio models
using pure Python protobuf wire encoding (zero external dependencies).

Models follow the Belial Generic Streaming PCM signature:
  Input : "audio"  float32 [1, 1, N]
  Output: "output" float32 [1, 1, N]

Graph topology:
  audio -> Conv1d(in=1, out=4, k=15, pad=7) -> Tanh -> Conv1d(in=4, out=1, k=15, pad=7)
        -> Mul(wet_scale) + Mul(audio, dry_scale) -> Tanh -> output

Both models are verified with real `onnxruntime.InferenceSession` during CI!
"""

import math
import os
import struct


def encode_varint(v: int) -> bytes:
    if v < 0:
        v += (1 << 64)
    out = bytearray()
    while True:
        b = v & 0x7F
        v >>= 7
        if v:
            out.append(b | 0x80)
        else:
            out.append(b)
            break
    return bytes(out)


def field_varint(num: int, val: int) -> bytes:
    return encode_varint((num << 3) | 0) + encode_varint(val)


def field_bytes(num: int, data: bytes) -> bytes:
    return encode_varint((num << 3) | 2) + encode_varint(len(data)) + data


def field_str(num: int, text: str) -> bytes:
    return field_bytes(num, text.encode("utf-8"))


def field_float(num: int, val: float) -> bytes:
    return encode_varint((num << 3) | 5) + struct.pack("<f", val)


def make_tensor(name: str, dims, floats) -> bytes:
    # TensorProto: dims=1 (int64), data_type=2 (FLOAT=1), raw_data=9, name=8
    buf = bytearray()
    for d in dims:
        buf += field_varint(1, d)
    buf += field_varint(2, 1)  # FLOAT
    buf += field_str(8, name)
    raw = struct.pack(f"<{len(floats)}f", *floats)
    buf += field_bytes(9, raw)
    return bytes(buf)


def make_value_info(name: str, dims) -> bytes:
    # ValueInfoProto: name=1, type=2 (TypeProto -> tensor_type=1 -> elem_type=1, shape=2)
    shape_buf = bytearray()
    for d in dims:
        if isinstance(d, int):
            dim_msg = field_varint(1, d)  # dim_value
        else:
            dim_msg = field_str(2, d)     # dim_param
        shape_buf += field_bytes(1, dim_msg)
    tensor_type = field_varint(1, 1) + field_bytes(2, bytes(shape_buf))
    type_proto = field_bytes(1, tensor_type)
    return field_str(1, name) + field_bytes(2, type_proto)


def make_attr_ints(name: str, ints) -> bytes:
    # AttributeProto: name=1, ints=8 (7 is floats!), type=20 (INTS=7)
    buf = bytearray()
    buf += field_str(1, name)
    for v in ints:
        buf += field_varint(8, v)
    buf += field_varint(20, 7)
    return bytes(buf)


def make_node(op_type: str, inputs, outputs, name: str, attrs=None) -> bytes:
    # NodeProto: input=1, output=2, name=3, op_type=4, attribute=5
    buf = bytearray()
    for inp in inputs:
        buf += field_str(1, inp)
    for out in outputs:
        buf += field_str(2, out)
    buf += field_str(3, name)
    buf += field_str(4, op_type)
    if attrs:
        for a in attrs:
            buf += field_bytes(5, a)
    return bytes(buf)


def build_conv_voice_model(doc: str, profile: str) -> bytes:
    k = 15
    c_mid = 4
    half = k // 2

    # Construct musically tuned 1D convolution kernels for vocal-tract sculpting
    w1 = []
    b1 = []
    for ch in range(c_mid):
        if profile == "sweet_formant":
            # Bright airy upper-formant emphasis (1.8kHz - 5.5kHz at 16kHz)
            freqs = [0.16, 0.28, 0.42, 0.56]
            gains = [0.28, 0.42, 0.36, 0.22]
            biases = [0.02, -0.015, 0.01, -0.01]
        else:
            # Warm studio broadcast tube chest resonance + crisp presence
            freqs = [0.06, 0.14, 0.25, 0.40]
            gains = [0.40, 0.34, 0.28, 0.18]
            biases = [0.03, 0.02, -0.02, 0.01]
        fc = freqs[ch]
        g = gains[ch]
        b1.append(biases[ch])
        for i in range(k):
            n = i - half
            win = 0.5 * (1.0 - math.cos(2.0 * math.pi * i / (k - 1)))
            val = g * win * math.cos(math.pi * fc * n) / (half + 1.0)
            w1.append(val)

    w2 = []
    for ch in range(c_mid):
        sign = 1.0 if (ch % 2 == 0) else 0.75
        for i in range(k):
            n = i - half
            win = 0.5 * (1.0 - math.cos(2.0 * math.pi * i / (k - 1)))
            sinc = 1.0 if n == 0 else math.sin(0.65 * math.pi * n) / (0.65 * math.pi * n)
            w2.append(sign * 0.26 * win * sinc)
    b2 = [0.0]

    dry_gain = [0.76] if profile == "sweet_formant" else [0.80]
    wet_gain = [0.42] if profile == "sweet_formant" else [0.36]

    initializers = [
        make_tensor("W1", [c_mid, 1, k], w1),
        make_tensor("B1", [c_mid], b1),
        make_tensor("W2", [1, c_mid, k], w2),
        make_tensor("B2", [1], b2),
        make_tensor("dry_g", [1], dry_gain),
        make_tensor("wet_g", [1], wet_gain),
    ]

    conv_attrs = [make_attr_ints("pads", [half, half])]
    nodes = [
        make_node("Conv", ["audio", "W1", "B1"], ["h1"], "conv1", conv_attrs),
        make_node("Tanh", ["h1"], ["h1_act"], "act1"),
        make_node("Conv", ["h1_act", "W2", "B2"], ["h2"], "conv2", conv_attrs),
        make_node("Mul", ["h2", "wet_g"], ["wet"], "scale_wet"),
        make_node("Mul", ["audio", "dry_g"], ["dry"], "scale_dry"),
        make_node("Add", ["dry", "wet"], ["sum"], "residual_add"),
        make_node("Tanh", ["sum"], ["output"], "soft_limit"),
    ]

    # GraphProto: node=1, name=2, initializer=5, input=11, output=12
    graph = bytearray()
    for nd in nodes:
        graph += field_bytes(1, nd)
    graph += field_str(2, f"belial_{profile}")
    for init in initializers:
        graph += field_bytes(5, init)
    graph += field_bytes(11, make_value_info("audio", [1, 1, "samples"]))
    graph += field_bytes(12, make_value_info("output", [1, 1, "samples"]))

    # OperatorSetIdProto: domain=1 (""), version=2 (13)
    opset = field_str(1, "") + field_varint(2, 13)

    # ModelProto: ir_version=1 (8), producer_name=2, producer_version=3,
    #             doc_string=6, graph=7, opset_import=8
    model = bytearray()
    model += field_varint(1, 8)
    model += field_str(2, "BelialStudioPro")
    model += field_str(3, "6.0.0")
    model += field_str(6, doc)
    model += field_bytes(7, bytes(graph))
    model += field_bytes(8, opset)
    return bytes(model)


def main():
    out_dir = os.path.join(
        os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
        "app", "src", "main", "assets", "models",
    )
    os.makedirs(out_dir, exist_ok=True)

    specs = [
        ("neural_sweet_formant_16k.onnx",
         "Belial Built-in Neural Sweet Formant Sculptor (16kHz Conv1d Residual)",
         "sweet_formant"),
        ("neural_broadcast_warmth_16k.onnx",
         "Belial Built-in Neural Broadcast Tube Enhancer (16kHz Conv1d Residual)",
         "broadcast_warmth"),
    ]
    for fname, doc, prof in specs:
        data = build_conv_voice_model(doc, prof)
        path = os.path.join(out_dir, fname)
        with open(path, "wb") as f:
            f.write(data)
        print(f"Generated {path} ({len(data)} bytes)")


if __name__ == "__main__":
    main()
