# Times the mesher (mesh_select.comp, mesh.comp, mesh_scan.comp) on the GPU without Minecraft, in the scene of /clouds benchmark.
# See README.md. python3 bench.py [key=value ...]
import os, sys, struct, json, ctypes as C
REPO=os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)),'..','..'))
sys.path.insert(0, REPO+'/experiments/render-compare'); sys.dont_write_bytecode=True
import numpy as np
from gl import *
opt=dict(a.split('=',1) for a in sys.argv[1:])
SH=REPO+'/src/main/resources/assets/cloudedhorizons/shaders'
MSH=opt.get('shaders',SH)  # the mesher's shaders and combine.comp to time
LOD=int(opt.get('lod',32)); REPS=int(opt.get('reps',15))
CAMX=float(opt.get('camx',0)); CAMY=float(opt.get('camy',-7.5))  # units: from the region centre, above the field bottom
WRAP=int(opt.get('wrap',0))  # texel of voxel 0, a multiple of 64, as after the level moved
glGenQueries=fn('glGenQueries',None,i,C.POINTER(u)); glBeginQuery=fn('glBeginQuery',None,u,u); glEndQuery=fn('glEndQuery',None,u)
glGetQueryObjectui64v=fn('glGetQueryObjectui64v',None,u,u,C.POINTER(C.c_uint64))
glUniform1ui=fn('glUniform1ui',None,i,u); glUniform4i=fn('glUniform4i',None,i,i,i,i,i)
glDeleteTextures=fn('glDeleteTextures',None,i,C.POINTER(u)); glActiveTexture=fn('glActiveTexture',None,u)
glClearBufferData=fn('glClearBufferData',None,u,u,u,u,vp); glGetBufferSubData=fn('glGetBufferSubData',None,u,C.c_ssize_t,C.c_ssize_t,vp)
glBufferSubData=fn('glBufferSubData',None,u,C.c_ssize_t,C.c_ssize_t,vp); glTexParameteri=fn('glTexParameteri',None,u,u,i)
glGetError=fn('glGetError',u)
def empty(n):
    b=u(); glGenBuffers(1,C.byref(b)); glBindBuffer(SSBO,b.value); glBufferData(SSBO,n,None,0x88E8); return b.value
q=u(); glGenQueries(1,C.byref(q))
def timed(f):
    glFinish(); glBeginQuery(0x88BF,q.value); f(); glMemoryBarrier(0xFFFFFFFF); glEndQuery(0x88BF)
    v=C.c_uint64(); glGetQueryObjectui64v(q.value,0x8866,C.byref(v)); return v.value/1e6
TYPE=opt.get('type','cumulonimbus')+'.json'  # built-in types first, as CloudTypes
t=json.load(open(next(p for p in (SH+'/../cloudtypes/'+TYPE,REPO+'/run/client/cloudtypes/'+TYPE) if os.path.exists(p)))); L=t['noiseLayers']
layers_b=b''.join(struct.pack('12f',l['scaleX'],l['scaleY'],l['scaleZ'],0,l['multiplier'],l['offset'],0,0,l['bottom'],l['height'],l['fadeBottom'],l['fadeTop']) for l in L)
bottom=min(l['bottom'] for l in L); top=max(l['bottom']+l['height'] for l in L)
HEIGHT=max(32,int(np.ceil(top/32))*32)  # of the field, as CloudRenderer: whole steps up to the highest band
type_b=struct.pack('4f4i',t['cutoff'],bottom,top,0,0,len(L),0,0)
half=3360; DIST=1680; FADE=200; DROP=32; BLEND=16
def level_chunks():
    cb=lambda l:32*(8<<l); reach=DIST*8
    last=lambda n:2*((reach+cb(n-1)-1)//cb(n-1)+1)
    n=1
    while n<4 and LOD*cb(n-1)//2<reach: n+=1
    while n<4 and last(n)>32: n+=1
    c=[LOD]*n; c[-1]=min(32,max(last(n),(LOD+1)//2+2)); return c
chunks=level_chunks(); levels=[]
glPixelStorei(0x0CF5,1)
gen=program(SH+'/generate.comp',SH+'/noise.glsl'); comb=program(MSH+'/combine.comp'); combine_ms=0
def bias(y,U):
    c=(y+.5)*U
    if c<bottom or c>top: return -1000.
    tot=-t['cutoff']
    for l in L:
        a,b=c-l['bottom'],l['bottom']+l['height']-c
        if a<0 or b<0: continue
        f_=min(1.,a/max(l['fadeBottom'],1e-6),b/max(l['fadeTop'],1e-6))
        tot+=l['offset']-(1-f_)*(abs(l['multiplier'])+max(l['offset'],0))
    return tot
for n,ch in enumerate(chunks):
    U=1<<n; SIZE=ch*32; LAY=HEIGHT//U; snap=64*U
    first=int(np.floor(CAMX/snap+.5))*64-SIZE//2; firstz=-SIZE//2
    cx=(first+np.arange(SIZE)+.5)*U; cz=(firstz+np.arange(SIZE)+.5)*U
    X,Z=np.meshgrid(cx,cz,indexing='xy')
    edge=np.minimum(np.minimum(X+half,half-X),np.minimum(Z+half,half-Z)); w=np.clip(edge/DROP,0,1)
    entry=np.where(edge>0,(255<<8)|(np.round(w*65535).astype(np.uint32)<<16),0xFFFF).astype(np.uint32)
    regmap=tex(TEX2D); glTexStorage2D(TEX2D,1,R32UI,SIZE,SIZE)
    glTexParameteri(TEX2D,0x2801,0x2600); glTexParameteri(TEX2D,0x2800,0x2600)
    entry=np.ascontiguousarray(np.roll(entry,(WRAP,WRAP),(0,1))); glTexSubImage2D(TEX2D,0,0,0,SIZE,SIZE,0x8D94,0x1405,entry.ctypes.data)
    T0x,T0z=first//32,firstz//32; cnt=ch; rows=(cnt*cnt+31)//32
    noise=tex(TEX3D); glTexStorage3D(TEX3D,1,0x822F,1024,rows*32,LAY)
    vox=tex(TEX3D); glTexStorage3D(TEX3D,1,R8,SIZE,SIZE,LAY)
    glTexParameteri(TEX3D,0x2801,0x2600); glTexParameteri(TEX3D,0x2800,0x2600)
    region_b=struct.pack('4f4i4i',-half,-half,half,half,0,first,firstz,cnt,T0x,T0z,cnt,0)
    req=b''.join(struct.pack('4i',T0x+k%cnt,T0z+k//cnt,k,0) for k in range(cnt*cnt))
    for b,d in enumerate([layers_b,type_b,region_b,req]): glBindBufferBase(SSBO,b,buf(d))
    glUseProgram(gen); G=Prog(gen); glBindImageTexture(0,noise,0,1,0,0x88B9,0x822F)
    glUniform3f(G.uSeedOffset,101.3,47.9,200.1); glUniform1f(G.uVoxelUnits,U)
    glDispatchCompute(4,4*cnt*cnt,LAY//4); glMemoryBarrier(0xFFFFFFFF); glFinish()
    glBindBufferBase(SSBO,3,buf(struct.pack('%di'%(cnt*cnt),*range(cnt*cnt))))
    glBindBufferBase(SSBO,4,buf(struct.pack('%df'%LAY,*[bias(y,U) for y in range(LAY)])))
    cells=empty((SIZE//8)**2*((LAY+31)//32)*8); glBindBufferBase(SSBO,5,cells)
    glUseProgram(comb); I=Prog(comb)
    glBindImageTexture(0,noise,0,1,0,0x88B8,0x822F); glBindImageTexture(2,vox,0,1,0,0x88B9,R8); glBindImageTexture(4,regmap,0,0,0,0x88B8,R32UI)
    glUniform2f(I.uRotation,1,0); glUniform1f(I.uSoftness,.1); glUniform1f(I.uShellVoxels,max(1.,3./U))
    glUniform2i(I.uOffset,0,0); glUniform2i(I.uWrap,WRAP%SIZE,WRAP%SIZE); glUniform1i(I.uSize,SIZE); glUniform1i(I.uLayers,LAY)
    fc=(CAMX/U-first,-firstz); glUniform2f(I.uFadeCentre,*fc); glUniform1f(I.uFadeEnd,DIST/U); glUniform1f(I.uFadeWidth,FADE/U); glUniform1f(I.uThinning,1.5)
    combine_ms+=np.median([timed(lambda:glDispatchCompute(SIZE//8,SIZE//8,1)) for _ in range(7)][2:])
    a=u(noise); glDeleteTextures(1,C.byref(a))
    x0=max(0,-half//U-first); x1=min(SIZE,half//U-first); z0=max(0,-half//U-firstz); z1=min(SIZE,half//U-firstz)
    levels.append(dict(cells=cells,U=U,SIZE=SIZE,LAY=LAY,vox=vox,reg=regmap,fc=fc,region=(x0,z0,x1,z1),chunks=ch))
nch=sum(l['chunks']**2 for l in levels); cb=rb=gb=bb=0
for n,l in enumerate(levels):  # the bases and blend bands, as CloudMesh and CloudRenderer.setBlendBands
    l['cb']=cb; l['rb']=nch+rb; l['gb']=gb; l['bb']=bb; l['gx']=(l['SIZE']+63)//64
    cb+=l['chunks']**2; rb+=l['LAY']*l['SIZE']; gb+=l['LAY']*l['SIZE']*l['gx']; bb+=l['LAY']*l['SIZE']*l['gx']//8
    cov=lambda m:levels[m]['SIZE']*levels[m]['U']/2-32*levels[m]['U']
    l['out']=(1e9,1.) if n==len(levels)-1 else (cov(n)/l['U'],BLEND/l['U'])
    l['in']=(-1e9,1.) if n==0 else ((cov(n-1)-BLEND)/l['U'],BLEND/l['U'])
ncmd=nch+rb; scanb=(ncmd+1023)//1024; MAXF=min(sum(l['SIZE']**2*l['LAY'] for l in levels)*6,(1<<30)//8)
faces=empty(MAXF*8); cmds=empty(ncmd*16); curs=empty(ncmd*4); blocks=empty(scanb*4); stats=empty(8)
groups=empty(gb*4); glist=empty(gb*4); blist=empty(bb*4); disp=empty(len(levels)*32)
for b,x in enumerate((faces,cmds,curs,blocks,stats,groups,glist,disp)): glBindBufferBase(SSBO,b,x)
cmd0=np.tile(np.array([0,1,0,0],np.uint32),ncmd); disp0=np.zeros(len(levels)*8,np.uint32)
progs=[program(MSH+'/mesh.comp',defines='#define SIZE %d\n'%l['SIZE']) for l in levels]
selects=[program(MSH+'/mesh_select.comp',defines='#define SIZE %d\n'%l['SIZE']) for l in levels]
scan=program(MSH+'/mesh_scan.comp')
glDispatchComputeIndirect=fn('glDispatchComputeIndirect',None,C.c_ssize_t)
def level_uniforms(P,n):  # CloudMesh.setLevelUniforms
    l=levels[n]; glUniform1i(P.uLevel,n); glUniform1i(P.uBlockBase,l['bb']); glUniform1i(P.uLayers,l['LAY'])
    glUniform2i(P.uWrap,WRAP%l['SIZE'],WRAP%l['SIZE']); glUniform2f(P.uFadeCentre,*l['fc']); glUniform1f(P.uFadeEnd,DIST/l['U'])
    glUniform2f(P.uBlendOut,*l['out']); glUniform2f(P.uBlendIn,*l['in']); glUniform4i(P.uRegion,*l['region'])
def select():  # CloudMesh.selectBlocks
    glBindBufferBase(SSBO,3,blist)
    for n,l in enumerate(levels):
        P=Prog(selects[n]); glUseProgram(selects[n]); glBindBufferBase(SSBO,0,l['cells']); level_uniforms(P,n)
        glUniform1i(P.uSizeDispatch,0); glDispatchCompute((l['gx']+7)//8,(l['SIZE']//8+7)//8,(l['LAY']+31)//32)
        glMemoryBarrier(0x2000); glUniform1i(P.uSizeDispatch,1); glDispatchCompute(1,1,1)
    glMemoryBarrier(0xFFFFFFFF); glBindBufferBase(SSBO,0,faces)
def mesh(count):  # CloudMesh.meshLevels
    glBindBuffer(0x90EE,disp); glBindBufferBase(SSBO,3,blist)
    for n,l in enumerate(levels):
        P=Prog(progs[n]); glUseProgram(progs[n]); glUniform1i(P.uCount,count)
        glActiveTexture(0x84C2); glBindTexture(TEX2D,l['reg']); glActiveTexture(0x84C0); glBindTexture(TEX3D,l['vox'])
        level_uniforms(P,n); glUniform1i(P.uChunkBase,l['cb']); glUniform1i(P.uRowCommandBase,l['rb'])
        glUniform1i(P.uGroupBase,l['gb']); glUniform1i(P.uCullBackFaces,1)
        glUniform3f(P.uCamera,l['fc'][0],CAMY/l['U'],l['fc'][1]); glUniform1f(P.uCullMargin,1/l['U']+1)
        glUniform1f(P.uFadeWidth,FADE*.25/l['U'])
        glDispatchComputeIndirect((2*n+(0 if count else 1))*16)
    glMemoryBarrier(0xFFFFFFFF)
ZERO=u(0)
def clear(): glBindBuffer(SSBO,groups); glClearBufferData(SSBO,R32UI,0x8D94,0x1405,C.byref(ZERO))
def reset():
    for b,d in ((cmds,cmd0),(disp,disp0)): glBindBuffer(SSBO,b); glBufferSubData(SSBO,0,d.nbytes,d.ctypes.data)
    glMemoryBarrier(0xFFFFFFFF)
def place():
    glBindBufferBase(SSBO,3,blocks)
    glUseProgram(scan); P=Prog(scan); glUniform1ui(P.uMaxVertices,MAXF*6); glUniform1ui(P.uOpaqueCommands,nch)
    for k in range(3):
        glUniform1i(P.uPass,k); glDispatchCompute(1 if k==1 else scanb,1,1); glMemoryBarrier(0xFFFFFFFF)
def read(b,n):
    a=np.zeros(n,np.uint32); glBindBuffer(SSBO,b); glGetBufferSubData(SSBO,0,n*4,a.ctypes.data); return a
T=[]
for k in range(REPS+2):
    reset(); T.append((timed(clear),timed(select),timed(lambda:mesh(1)),timed(place),timed(lambda:mesh(0))))
T=np.array(T[2:]); m=np.median(T,axis=0)
print(glGetString(0x1F01).decode(),'levels',[(l['SIZE'],l['LAY']) for l in levels])
print('combine %.2f ms'%combine_ms)
print('clear %.2f  select %.2f  count %.2f  scan %.2f  write %.2f  sum %.2f ms (median of %d)'%(*m,m.sum(),REPS))
print('write min %.2f max %.2f'%(T[:,4].min(),T[:,4].max()))
total,opaque=(int(x)//6 for x in read(stats,2)); total=min(total,MAXF)
listed=read(disp,len(disp0))[3::4]
print('faces %d, opaque %d, groups counted %.1f %%, with faces %.1f %%'%(total,opaque,100*listed[0::2].sum()/bb,100*listed[1::2].sum()/gb))
f_=read(faces,total*2).view(np.uint64); c_=read(cmds,ncmd*4)
if 'save' in opt: np.savez(opt['save'],faces=f_,commands=c_,opaque=opaque)
if 'compare' in opt:
    o=np.load(opt['compare'])
    print('commands equal',np.array_equal(o['commands'],c_),', translucent faces equal in order',np.array_equal(o['faces'][opaque:],f_[opaque:]),
          ', opaque faces equal as a set',np.array_equal(np.sort(o['faces'][:opaque]),np.sort(f_[:opaque])))
print('GL error',glGetError())
