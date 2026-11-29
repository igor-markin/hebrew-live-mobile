"""Recognizer events of a call WAV for the replay on a computer (ReplayTest): per 100 ms chunk, what LiveEngine
gets from sherpa-onnx on the phone, with the same endpoint rules.

    python3 scripts/asr_events.py app/src/main/assets/asr/ CALL.wav EVENTS.jsonl

Needs numpy, soundfile and sherpa-onnx (pip). The WAV and the events are call content: keep them out of the repo.
"""
import os, sys, json, soundfile as sf, sherpa_onnx
d = os.path.join(sys.argv[1], '')
r = sherpa_onnx.OnlineRecognizer.from_transducer(tokens=d+'tokens.txt', encoder=d+'encoder.int8.onnx', decoder=d+'decoder.int8.onnx',
    joiner=d+'joiner.int8.onnx', model_type='zipformer2', num_threads=2, sample_rate=16000, feature_dim=80,
    decoding_method='greedy_search', enable_endpoint_detection=True, rule1_min_trailing_silence=1000,
    rule2_min_trailing_silence=0.8, rule3_min_utterance_length=30)
a, sr = sf.read(sys.argv[2], dtype='float32')
if sr == 48000: a = a[:len(a)//3*3].reshape(-1, 3).mean(1)
s = r.create_stream(); out = open(sys.argv[3], 'w'); fed = 0; start = 0.0
for i in range(0, len(a), 1600):
    c = a[i:i+1600]; s.accept_waveform(16000, c); fed += len(c); dec = False
    while r.is_ready(s): r.decode_stream(s); dec = True
    res = r.get_result_all(s); ep = r.is_endpoint(s)
    out.write(json.dumps(dict(audio_s=fed/16000, tokens=list(res.tokens), ts=list(res.timestamps), decoded=dec, endpoint=ep, stream_start=start), ensure_ascii=False) + '\n')
    if ep: r.reset(s); start = fed/16000
s.input_finished()
while r.is_ready(s): r.decode_stream(s)
res = r.get_result_all(s)
out.write(json.dumps(dict(audio_s=fed/16000, tokens=list(res.tokens), ts=list(res.timestamps), decoded=True, endpoint=False, stream_start=start, final=True), ensure_ascii=False) + '\n')
