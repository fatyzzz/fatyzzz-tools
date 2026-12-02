import sys, numpy as np, wave, struct
class sf:
    @staticmethod
    def read(p, always_2d=True):
        b=open(p,'rb').read(); i=12
        while i<len(b):
            cid=b[i:i+4]; n=struct.unpack('<I',b[i+4:i+8])[0]
            if cid==b'fmt ': fmt,ch,sr=struct.unpack('<HHI',b[i+8:i+16]); bits=struct.unpack('<H',b[i+22:i+24])[0]
            if cid==b'data':
                d=b[i+8:i+8+n]
                if fmt==3: x=np.frombuffer(d,'<f4').astype(float)
                elif bits==16: x=np.frombuffer(d,'<i2')/32768.
                elif bits==24:
                    u=np.frombuffer(d,'u1').reshape(-1,3).astype(np.int32); x=((u[:,0]|(u[:,1]<<8)|(u[:,2]<<16))<<8>>8)/8388608.
                else: x=np.frombuffer(d,'<i4')/2147483648.
                return x[:len(x)//ch*ch].reshape(-1,ch), sr
            i+=8+n+(n&1)
a, sr = sf.read(sys.argv[1], always_2d=True); b, _ = sf.read(sys.argv[2], always_2d=True)
n = min(len(a), len(b)); a = a[:n]; b = b[:n]
d = a - b
db = lambda x: 10*np.log10(np.mean(x**2)+1e-30)
print("len %d/%d  ref %.1f dB  out %.1f dB  residual %.1f dB rel" % (len(a), len(b), db(a), db(b), db(d)-db(a)))
w = sr//4
for i in range(0, n, w):
    print("%5.2fs %6.1f" % (i/sr, db(d[i:i+w])-db(a)), end="  ")
    if (i//w) % 6 == 5: print()
print()
