# Times the cloud draw (CloudMesh.draw) on the GPU without Minecraft, after bench.py's mesh. See README.md.
# python3 draw.py [key=value ...]
import os, sys, math
BENCH=os.path.join(os.path.dirname(os.path.abspath(__file__)),'bench.py')
if not any(a.startswith('reps=') for a in sys.argv): sys.argv.append('reps=1')
__file__=BENCH; exec(compile(open(BENCH).read(),BENCH,'exec'))
PITCH=float(opt.get('pitch',0)); W_,H_=int(opt.get('width',3840)),int(opt.get('height',2160)); HALF=int(opt.get('half',1))
def F(n,*a): return fn(n,None,*a)
glDisable=F('glDisable',u); glDepthMask=F('glDepthMask',C.c_ubyte); glBlendFuncSeparate=F('glBlendFuncSeparate',u,u,u,u)
glMDI=F('glMultiDrawArraysIndirect',u,vp,i,i); glMDEI=F('glMultiDrawElementsIndirect',u,u,vp,i,i)
glBlit=F('glBlitFramebuffer',i,i,i,i,i,i,i,i,u,u); glFTex=F('glFramebufferTexture2D',u,u,u,u,i); glColorMask=F('glColorMask',*[C.c_ubyte]*4)
glBlendFunc=F('glBlendFunc',u,u)
D24S8=0x88F0
def fbo(w,h,depthtex=False):
    c=tex(TEX2D); glTexStorage2D(TEX2D,1,0x8058,w,h); glTexParameteri(TEX2D,0x2801,0x2601); glTexParameteri(TEX2D,0x2800,0x2601); glTexParameteri(TEX2D,0x2802,0x812F); glTexParameteri(TEX2D,0x2803,0x812F)
    d=tex(TEX2D); glTexStorage2D(TEX2D,1,DEPTHF,w,h); glTexParameteri(TEX2D,0x2801,0x2600); glTexParameteri(TEX2D,0x2800,0x2600)
    b=u(); glGenFramebuffers(1,C.byref(b)); glBindFramebuffer(0x8D40,b.value)
    glFTex(0x8D40,0x8CE0,TEX2D,c,0); glFTex(0x8D40,0x821A if DEPTHF==D24S8 else 0x8D00,TEX2D,d,0)
    assert glCheckFramebufferStatus(0x8D40)==0x8CD5; return b.value,c,d
DEPTHF=int(opt.get('depth','0x81A6'),0)
scene=fbo(W_,H_); hw,hh=W_//2,H_//2; halfb=fbo(hw,hh); copy=fbo(W_,H_)
pyr=tex(TEX2D); PL=max(hw,hh).bit_length(); glTexStorage2D(TEX2D,PL,0x822E,hw,hh); glTexParameteri(TEX2D,0x2801,0x2700); glTexParameteri(TEX2D,0x2800,0x2600)
# matrices, column-major via transpose
lw=levels[-1]['SIZE']*8*levels[-1]['U']; near,far=float(opt.get('near',1)),math.sqrt(2*lw*lw+2048**2); fy=1/math.tan(math.radians(70)/2)
proj=np.array([[fy*H_/W_,0,0,0],[0,fy,0,0],[0,0,-(far+near)/(far-near),-2*far*near/(far-near)],[0,0,-1,0]],np.float64)
def rot(a,ax):
    a=math.radians(a); c,s=math.cos(a),math.sin(a); m=np.eye(4)
    if ax=='x': m[1,1]=c;m[1,2]=-s;m[2,1]=s;m[2,2]=c
    else: m[0,0]=c;m[0,2]=s;m[2,0]=-s;m[2,2]=c
    return m
view=rot(PITCH,'x')@rot(-90+180,'y')
pj=np.ascontiguousarray(proj.T,np.float32); vw=np.ascontiguousarray(view.T,np.float32); vp4=proj@view
cam=np.array([CAMX*8,CAMY*8,0.])
# chunk records, regions
rec=[]
for n,l in enumerate(levels):
    vs=8*l['U']; l['o']=(round((CAMX/l['U']-l['fc'][0]))*vs, round(-l['fc'][1])*vs); l['vs']=vs
    for k in range(l['chunks']**2): rec.append((l['o'][0]+k%l['chunks']*32*vs,0,l['o'][1]+k//l['chunks']*32*vs,vs))
rec=np.array(rec,np.int32); chunkb=buf(rec.tobytes())
rg=np.zeros((len(levels)*256,6),np.float32); rg[:,2]=bottom; rg[:,3]=top; rg[:,4]=t.get('storminess',.5); regb=buf(rg.tobytes())
rowsn=rb; LISTED=min(MAXF,int(opt.get('maxfaces',1024*16384))); lblocks=(2*rowsn+1023)//1024  # as in CloudMesh
stretches=empty(2*rowsn*8); flist=empty(LISTED*4); ldraw=empty(1024*20); lblock=empty((5+1024)*4)
culled=empty(LISTED*4); masks=empty((LISTED+16383)//16384*256*8); CULLING=int(opt.get('cull',1))
indices=(np.arange(16384)[:,None]*4+np.array([0,1,2,0,2,3])).astype(np.uint16)
vao=u(); glGenVertexArrays(1,C.byref(vao)); glBindVertexArray(vao.value); ib=u(); glGenBuffers(1,C.byref(ib)); glBindBuffer(0x8893,ib.value); glBufferData(0x8893,indices.nbytes,indices.ctypes.data,0x88E4)
evao=u(); glGenVertexArrays(1,C.byref(evao))
def setup(p,listed):
    P=Prog(p); glUseProgram(p); glUniform1i(P.uListed,listed); glUniformMatrix4fv(P.uProj,1,0,pj.ctypes.data); glUniformMatrix4fv(P.uView,1,0,vw.ctypes.data)
    fl=np.floor(cam).astype(int); fr=cam-fl; glUniform3i(P.uCameraBlock,*map(int,fl)); glUniform3f(P.uCameraFraction,*fr); glUniform3f(P.uColour,1,1,1)
    for b,x in enumerate((faces,chunkb,regb,culled if CULLING else flist)): glBindBufferBase(SSBO,b,x)
    glBindVertexArray(vao.value)
DRAW=program_vf(SH+'/mesh.vsh',SH+'/mesh.fsh'); COMP=program_vf(SH+'/composite.vsh',SH+'/composite.fsh'); HIZ=program(SH+'/hiz.comp'); LIST=program(SH+'/face_list.comp'); CULL=program(SH+'/face_cull.comp')
ORD=[program(SH+'/order.comp',defines='#define SIZE %d\n'%l['SIZE']) for l in levels]
# visible chunk runs, CPU like drawVisibleChunks
planes=[vp4[3]+(1 if p%2==0 else -1)*vp4[p//2] for p in range(5)]
lo=np.array([rec[:,0]-cam[0],rec[:,1]-cam[1],rec[:,2]-cam[2]],float); marg=.55*rec[:,3]; lo[0]-=marg; lo[2]-=marg
hi=lo+np.array([32*rec[:,3]+2*marg,np.full(len(rec),HEIGHT*8.),32*rec[:,3]+2*marg]); vis=np.ones(len(rec),bool)
for p in planes: vis&=sum(p[a]*(hi[a] if p[a]>0 else lo[a]) for a in range(3))+p[3]>=0
runs=[]; s0=None
for k,v in enumerate(list(vis)+[False]):
    if v and s0 is None: s0=k
    if not v and s0 is not None: runs.append((s0,k-s0)); s0=None
def opaque_draw(p):
    glBindFramebuffer(0x8D40,scene[0]); glViewport(0,0,W_,H_); glDepthMask(1); glClearColor(.5,.6,.9,1); glClear(0x4500)
    def go():
        for a,n in runs: glMDI(4,a*16,n,16)
    glEnable(0x0B71); glDepthFunc(0x0203); glEnable(0x0B44); glDisable(0x0BE2); setup(p,0); glBindBuffer(0x8F3F,cmds); return go
def hiz():
    glBindFramebuffer(0x8CA8,scene[0]); glBindFramebuffer(0x8CA9,copy[0]); glBlit(0,0,W_,H_,0,0,W_,H_,0x100,0x2600)
    glUseProgram(HIZ); P=Prog(HIZ); glActiveTexture(0x84C0); glBindTexture(TEX2D,copy[2]); glUniform1i(P.uDepth,0); sw,sh=W_,H_
    for k in range(PL):
        w,h=max(1,hw>>k),max(1,hh>>k); glBindImageTexture(0,pyr,k,0,0,0x88B9,0x822E)
        if k: glBindImageTexture(1,pyr,k-1,0,0,0x88B8,0x822E)
        glUniform1i(P.uLevel,k); glUniform2i(P.uSourceSize,sw,sh); glUniform2i(P.uDestinationSize,w,h); glDispatchCompute((w+7)//8,(h+7)//8,1); glMemoryBarrier(0x28); sw,sh=w,h
def order(occ=1):
    glActiveTexture(0x84C3); glBindTexture(TEX2D,pyr); glActiveTexture(0x84C0)
    glBindBufferBase(SSBO,0,faces); glBindBufferBase(SSBO,1,cmds); glBindBufferBase(SSBO,3,stretches); sb=0
    for n in range(len(levels)-1,-1,-1):
        l=levels[n]; p=ORD[n]; P=Prog(p); glUseProgram(p); lr=l['LAY']*l['SIZE']
        glUniform1i(P.uLayers,l['LAY']); glUniform1i(P.uRowCommandBase,l['rb']); glUniform1i(P.uChunkBase,l['cb']); glUniform1i(P.uSlotBase,sb)
        glUniform3i(P.uCameraVoxel,math.floor(l['fc'][0]),math.floor(CAMY/l['U']),math.floor(l['fc'][1])); glUniform1i(P.uCull,1); glUniform1i(P.uOcclusion,occ)
        glUniform1i(P.uHiZLevels,PL); glUniform2i(P.uHiZViewport,W_,H_); glUniformMatrix4fv(P.uProj,1,0,pj.ctypes.data); glUniformMatrix4fv(P.uView,1,0,vw.ctypes.data)
        glUniform3f(P.uOrigin,l['o'][0]-cam[0],-cam[1],l['o'][1]-cam[2]); glUniform1f(P.uVoxelSize,l['vs']); glUniform1f(P.uMargin,.55)
        glDispatchCompute((lr+63)//64,1,1); sb+=2*lr
def face_list():
    glUseProgram(LIST); P=Prog(LIST); glUniform1ui(P.uStretches,2*rowsn); glUniform1ui(P.uMaxFaces,LISTED)
    for b,x in ((3,stretches),(4,ldraw),(5,flist),(6,lblock)): glBindBufferBase(SSBO,b,x)
    for k in range(3): glMemoryBarrier(0x2000); glUniform1i(P.uPass,k); glDispatchCompute(1 if k==1 else lblocks,1,1)
    glMemoryBarrier(0xFFFFFFFF)
def cull():  # CloudMesh.cullFaceList
    glUseProgram(CULL); P=Prog(CULL); glUniformMatrix4fv(P.uProj,1,0,pj.ctypes.data); glUniformMatrix4fv(P.uView,1,0,vw.ctypes.data)
    fl=np.floor(cam).astype(int); fr=cam-fl; glUniform3i(P.uCameraBlock,*map(int,fl)); glUniform3f(P.uCameraFraction,*fr)
    glUniform1i(P.uHiZLevels,PL); glUniform2i(P.uHiZViewport,W_,H_); glUniform1f(P.uWiden,1 if HALF else .01)
    glActiveTexture(0x84C3); glBindTexture(TEX2D,pyr); glActiveTexture(0x84C0); glBindBuffer(0x90EE,lblock)
    for b,x in enumerate((faces,chunkb,regb,flist,ldraw,culled,lblock,masks)): glBindBufferBase(SSBO,b,x)
    for k in range(3):
        glMemoryBarrier(0x2000); glUniform1i(P.uPass,k)
        if k==1: glDispatchCompute(1,1,1)
        else: glDispatchComputeIndirect(4)
    glMemoryBarrier(0xFFFFFFFF)
def trans_begin(p,w=hw,h=hh,target=None):
    t_=target or halfb; glBindFramebuffer(0x8CA8,scene[0]); glBindFramebuffer(0x8CA9,t_[0]); glViewport(0,0,w,h)
    if t_ is not scene: glDepthMask(1); glBlit(0,0,W_,H_,0,0,w,h,0x100,0x2600)
    glBindFramebuffer(0x8D40,t_[0]); glClearColor(0,0,0,0)
    if t_ is not scene: glClear(0x4000)
    glEnable(0x0B71); glEnable(0x0B44); glEnable(0x0BE2); glBlendFuncSeparate(0x302,0x303,1,0x303); glDepthMask(0); setup(p,1)
    glBindBuffer(0x8F3F,ldraw)
def trans_draw(): glMDEI(4,0x1403,None,1024,20)
def composite():
    glBindFramebuffer(0x8D40,scene[0]); glViewport(0,0,W_,H_); glDisable(0x0B71); glDisable(0x0B44); glEnable(0x0BE2); glBlendFunc(1,0x303)
    glUseProgram(COMP); glUniform1i(Prog(COMP).uClouds,0); glActiveTexture(0x84C0); glBindTexture(TEX2D,halfb[1]); glBindVertexArray(evao.value); glDrawArrays(4,0,3)
def med(pre,f,n=15):
    r=[]
    for _ in range(n): pre(); r.append(timed(f))
    return float(np.median(r[2:]))
def opaque_ms():
    r=[]
    for _ in range(15): go=opaque_draw(DRAW); r.append(timed(go))
    return float(np.median(r[2:]))
def full():
    if HALF: trans_begin(DRAW); trans_draw(); composite()
    else: trans_begin(DRAW,W_,H_,scene); trans_draw()
NONE=lambda:None
o=opaque_ms(); h=med(NONE,hiz); d=med(NONE,order); l=med(NONE,face_list); c=med(face_list,cull) if CULLING else 0.; opaque_draw(DRAW)(); x=med(NONE,full)
print('draw: opaque %.2f  occlusion depth %.2f  order %.2f  face list %.2f  culling %.2f  translucent %.2f  sum %.2f ms'%(o,h,d,l,c,x,o+h+d+l+c+x))
print('listed translucent faces %.2f M, drawn %.2f M'%(read(lblock,1)[0]/1e6,read(ldraw,5120)[::5].sum()/6e6))
opaque_draw(DRAW)(); full()
a=np.zeros((H_,W_,4),np.uint8); glBindFramebuffer(0x8D40,scene[0]); glPixelStorei(0x0D05,1); glReadPixels(0,0,W_,H_,0x1908,0x1401,a.ctypes.data); a=a[::-1,:,:3]
if 'image' in opt: np.save(opt['image'],a)
if 'reference' in opt: print('largest image difference',int(abs(a.astype(int)-np.load(opt['reference'])).max()))
print('GL error',glGetError())
