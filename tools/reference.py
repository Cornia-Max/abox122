"""Reference for the streaming loop in app/src/main/java/app/undertone/engine/StreamingConverter.kt.

  python tools/reference.py <folder with the MeanVC2-ONNX graphs>

Converts app/src/test/fixture/in.f32 with the stored noise and voiceprint, and compares the result with out.f32.
Needs numpy and onnxruntime 1.32. Rows of numbers are 32-bit little-endian floats at 16 kHz.
"""
import os, sys, time
import numpy as np, onnxruntime as ort
B=os.path.join(sys.argv[1],'')
def sess(f,th=1):
    o=ort.SessionOptions(); o.intra_op_num_threads=th; o.inter_op_num_threads=1; o.log_severity_level=3
    return ort.InferenceSession(B+f,o,providers=['CPUExecutionProvider'])
class Conv:
    """Streaming MeanVC2 host loop. 160 ms in, 160 ms out."""
    def __init__(s,emb,q='.int8',scale=32768.,interp='linear',steps=(1.,.8,0.),th=1,seed=0,kvstep='last',voc_left=24,look=3,offs=8,pos_reset=4980,keep=36):
        s.fb=sess('fbank.onnx',th); s.asr=sess(f'asr{q}.onnx',th); s.dit=sess(f'dit{q}.onnx',th); s.voc=sess(f'vocos{q}.onnx',th)
        k,v=sess('gtm.onnx').run(None,{'spks':emb}); s.k,s.v,s.e=k,v,emb
        s.scale,s.interp,s.steps,s.kvstep=scale,interp,steps,kvstep; s.rng=np.random.default_rng(seed); s.voc_left,s.look=voc_left,look
        s.offs0=offs; s.keep=keep; s.pos_reset=pos_reset; s.reset(); s.t={'fbank':0,'asr':0,'dit':0,'voc':0}
    def reset(s):
        s.pcm=np.zeros(0,np.float32); s.feats=np.zeros((0,80),np.float32); s.reset_asr(); s.last_bn=None
        s.bn=np.zeros((0,256),np.float32); s.reset_dit()
        s.noise=s.rng.standard_normal((4,80)).astype(np.float32); s.mel=np.zeros((0,80),np.float32); s.done=0; s.tail=None; s.melbase=0
    def reset_asr(s): s.att=np.zeros((6,4,8,128),np.float32); s.cnn=np.zeros((6,1,256,8),np.float32); s.off=s.offs0
    def reset_dit(s): s.kc=[np.zeros((1,2,0,64),np.float32) for _ in range(8)]; s.doff=0
    def push(s,x):
        out=[]; s.pcm=np.concatenate([s.pcm,x])
        n=(len(s.pcm)-400)//160+1
        if n>0:
            t=time.perf_counter(); fr=np.stack([s.pcm[i*160:i*160+400] for i in range(n)])*s.scale
            s.feats=np.concatenate([s.feats,s.fb.run(None,{'frames':fr.astype(np.float32)})[0]]); s.pcm=s.pcm[n*160:]; s.t['fbank']+=time.perf_counter()-t
        while len(s.feats)>=19:
            t=time.perf_counter()
            if s.off+4>s.pos_reset: s.off=s.offs0+8
            bn,s.att,s.cnn=s.asr.run(None,{'xs':s.feats[None,:19],'offset':np.array(s.off,np.int64),'required_cache_size':np.array(8,np.int64),'att_cache':s.att,'cnn_cache':s.cnn})
            s.off+=4; s.feats=s.feats[16:]; bn=bn[0]
            if s.interp=='linear':
                p=np.concatenate([(bn[:1] if s.last_bn is None else s.last_bn),bn]); s.last_bn=bn[-1:]
                f=np.arange(1,17)/4; i=np.minimum(f.astype(int),3); w=(f-i)[:,None]; up=p[i]*(1-w)+p[i+1]*w
            else: up=np.repeat(bn,4,0)
            s.bn=np.concatenate([s.bn,up.astype(np.float32)]); s.t['asr']+=time.perf_counter()-t
            while len(s.bn)>=16: s._dit()
        return s._voc()
    def _dit(s,):
        t0=time.perf_counter(); c=s.bn[None,:16]; ns=s.rng.standard_normal((12,80)).astype(np.float32); z=np.concatenate([s.noise,ns]); s.noise=z[12:]; x=z[None]
        for j,(t,r) in enumerate(zip(s.steps[:-1],s.steps[1:])):
            fd={'x':x.astype(np.float32),'t':np.array([t],np.float32),'r':np.array([r],np.float32),'cond':c,'spks':s.e,'k_mem':s.k,'v_mem':s.v,'offset':np.array(s.doff,np.int64)}
            for l in range(4): fd[f'k_cache{l}']=s.kc[2*l]; fd[f'v_cache{l}']=s.kc[2*l+1]
            o=s.dit.run(None,fd); x=x-(t-r)*o[0]
            if (s.kvstep=='first' and j==0) or (s.kvstep=='last' and j==len(s.steps)-2): new=o[1:]
        s.kc=[k[:,:,-s.keep:] for k in new]; s.doff+=12; s.bn=s.bn[12:]; s.mel=np.concatenate([s.mel,(x[0,:12]+1)/2]); s.t['dit']+=time.perf_counter()-t0
    def _voc(s):
        # emit samples for mel frames [done, avail-look); cross-fade 20 ms over the previous chunk's tail
        t=time.perf_counter(); avail=s.melbase+len(s.mel); end=avail-1-s.look; out=np.zeros(0,np.float32)
        if end-s.done>=8:
            a=max(s.melbase,s.done-s.voc_left); w=s.voc.run(None,{'mel':s.mel[a-s.melbase:].T[None].astype(np.float32)})[0].ravel()
            o0=(s.done-a)*160; seg=w[o0:o0+(end-s.done)*160+320].copy()
            body=seg[:(end-s.done)*160]
            if s.tail is not None:
                n=min(len(s.tail),320); r=.5-.5*np.cos(np.pi*(np.arange(n)+.5)/n); body[:n]=body[:n]*r+s.tail[:n]*(1-r)
            s.tail=seg[(end-s.done)*160:]; s.done=end; out=body
            k=max(0,s.done-s.voc_left-s.melbase); s.mel=s.mel[k:]; s.melbase+=k
        s.t['voc']+=time.perf_counter()-t; return out
    def run(s,x,chunk=2560):
        x=np.concatenate([x,np.zeros(8000,np.float32)]); o=[s.push(x[i:i+chunk]) for i in range(0,len(x),chunk)]; return np.concatenate(o)


if __name__=='__main__':
    d=os.path.join(os.path.dirname(os.path.abspath(__file__)),'../app/src/test/fixture/'); g=lambda f:np.fromfile(d+f,'<f4'); n=g('noise.f32'); at=[320]
    class Stored:
        def standard_normal(s,shape): k=int(np.prod(shape)); v=n[at[0]:at[0]+k].reshape(shape); at[0]+=k; return v
    c=Conv(g('emb.f32')[None]); c.rng=Stored(); c.noise=n[:320].reshape(4,80); x=g('in.f32'); want=g('out.f32')
    y=np.concatenate([c.push(x[i:i+2560]) for i in range(0,len(x)-2559,2560)]); e=((y-want)**2).sum(); print('identical' if e==0 else 'SNR %.1f dB'%(10*np.log10((want**2).sum()/e)))
