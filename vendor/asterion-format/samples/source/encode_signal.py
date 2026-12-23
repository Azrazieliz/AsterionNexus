"""Author the public one-second VP8 signal fixture with FFmpeg; no external media input."""
from pathlib import Path
import subprocess,math
W,H,FPS=160,96,20
def frame(t):
    pixels=bytearray(b"\x12\x1d\x19"*(W*H))
    for x in range(W):
        y=round(H/2+28*math.sin(2*math.pi*(x/W*2-t/FPS)))
        for j in range(y-1,y+2):
            i=(j*W+x)*3;pixels[i:i+3]=b"\xac\xdf\xae"
    return pixels
if __name__=="__main__":
    output=Path(__file__).with_name("signal.webm")
    subprocess.run(["ffmpeg","-loglevel","error","-y","-f","rawvideo","-pixel_format","rgb24","-video_size","160x96",
                    "-framerate","20","-i","pipe:0","-an","-c:v","libvpx","-threads","1","-b:v","64k",
                    "-fflags","+bitexact","-flags:v","+bitexact",str(output)],input=b"".join(frame(t) for t in range(FPS)),check=True)
