"""Optional host smoke test of the libopus C API used by RiderMesh.
Requires a host-installed shared libopus; does not build or test Android JNI.
"""
import ctypes as c
import ctypes.util
import math

name = ctypes.util.find_library("opus")
if not name:
    raise SystemExit("SKIP: host shared libopus not installed")
lib = c.CDLL(name)
P, I, S, B = c.c_void_p, c.c_int, c.c_int16, c.c_ubyte
def bind(name, args, result):
    f = getattr(lib, name)
    f.argtypes, f.restype = args, result
    return f

version = bind("opus_get_version_string", [], c.c_char_p)
enc_create = bind("opus_encoder_create", [I,I,I,c.POINTER(I)], P)
dec_create = bind("opus_decoder_create", [I,I,c.POINTER(I)], P)
encode = bind("opus_encode", [P,c.POINTER(S),I,c.POINTER(B),I], I)
decode = bind("opus_decode", [P,c.POINTER(B),I,c.POINTER(S),I,I], I)
enc_ctl = bind("opus_encoder_ctl", [P,I], I)
dec_ctl = bind("opus_decoder_ctl", [P,I], I)
samples_in_packet = bind("opus_packet_get_nb_samples", [c.POINTER(B),I,I], I)
channels = bind("opus_packet_get_nb_channels", [c.POINTER(B)], I)
enc_destroy = bind("opus_encoder_destroy", [P], None)
dec_destroy = bind("opus_decoder_destroy", [P], None)
err = I()
enc = enc_create(48000,1,2048,c.byref(err))
assert enc and err.value == 0
dec = dec_create(48000,1,c.byref(err))
assert dec and err.value == 0
try:
    for request, value in [(4002,24000),(4010,5),(4016,0),(4014,10),(4012,1)]:
        assert enc_ctl(enc,request,I(value)) == 0
    packet = (B*1275)()
    pcm, output = (S*960)(), (S*960)()
    decoded = concealed = fec = peak = 0
    for frame in range(500):
        if frame in (100, 200, 300, 400):
            assert enc_ctl(enc,4002,I({100:16000,200:12000,300:16000,400:24000}[frame])) == 0
        for i in range(960):
            pcm[i] = int(8000*math.sin(2*math.pi*440*(frame*960+i)/48000))
        n = encode(enc,pcm,960,packet,1275)
        assert 0 < n <= 1275
        assert channels(packet) == 1
        assert samples_in_packet(packet,n,48000) == 960
        if frame % 50 in (20,21):
            assert decode(dec,None,0,output,960,0) == 960
            concealed += 1
        elif frame % 50 == 22:
            continue
        else:
            if frame % 50 == 23:
                assert decode(dec,packet,n,output,960,1) == 960
                fec += 1
            assert decode(dec,packet,n,output,960,0) == 960
            decoded += 1
            peak = max(peak,max(map(abs,output)))
        if frame % 100 == 99:
            assert dec_ctl(dec,4028) == 0
    assert peak > 100
    assert decoded == 470 and concealed == 20 and fec == 10
    print(f"{version().decode()}: {decoded} decoded frames, {concealed} PLC frames, {fec} FEC requests with PLC fallback, 5 resets; peak={peak}")
finally:
    enc_destroy(enc)
    dec_destroy(dec)
