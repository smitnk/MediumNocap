import {Scene, OrthographicCamera, WebGLRenderer, HemisphereLight, DirectionalLight,
        Vector3, Matrix4, Quaternion, Box3, SRGBColorSpace} from 'three';
import {GLTFLoader} from 'three/examples/jsm/loaders/GLTFLoader.js';

const status = document.querySelector('#status');
const scene = new Scene(), camera = new OrthographicCamera(-1,1,1,-1,.01,50);
camera.position.z = 8;
let renderer, model, bones, rest, pose, generation=0, yaw=0, radius=1;
const key = new DirectionalLight(0xfff2e2,2.2);
key.position.set(3,5,5);
scene.add(key,new HemisphereLight(0xfffaff,0xa2b5cd,1.9));

const previous=new Map();
let animation=0;
function resetMotion(){
    cancelAnimationFrame(animation);
    previous.clear();
}
let half=false, topY=1, exporting=false;
function frameCamera(aspect){
    // The lower edge in half view sits at the waist even on narrow screens.
    const span=half?topY*.57:radius*Math.max(1,1/aspect);
    camera.right=span*aspect;
    camera.left=-camera.right;
    camera.top=span;
    camera.bottom=-span;
    camera.position.y=half?span-.035*topY:0;
    camera.updateProjectionMatrix();
}
window.setHalf=value=>{half=value;if(exporting)frameCamera(1);else resize()};
function resize(){
    if(!renderer || exporting) return;
    const {clientWidth:w,clientHeight:h}=renderer.domElement;
    if(!w || !h) return;
    // CSS fixes the canvas to the WebView. Resize only the backing buffer.
    renderer.setSize(w,h,false);
    frameCamera(w/h);
    draw();
}

function dispose(root){
    const resources=new Set();
    root.traverse(o=>{
        if(!o.isMesh) return;
        resources.add(o.geometry);
        resources.add(o.material);
        if(o.skeleton) resources.add(o.skeleton);
        for(const t of Object.values(o.material)) if(t?.isTexture) resources.add(t);
    });
    for(const item of resources){
        if(item.isTexture) item.image?.close?.();
        item.dispose();
    }
}

function init(){
    renderer=new WebGLRenderer({antialias:true});
    renderer.setPixelRatio(1);
    renderer.outputColorSpace=SRGBColorSpace;
    renderer.setClearColor(0x101820);
    const canvas=renderer.domElement;
    document.body.append(canvas);
    let start;
    canvas.onpointerdown=e=>{if(exporting)return;start=e.clientX; canvas.setPointerCapture(e.pointerId)};
    canvas.onpointermove=e=>{
        if(!canvas.hasPointerCapture(e.pointerId)) return;
        yaw+=(e.clientX-start)*4/innerWidth;
        start=e.clientX;
        draw();
    };
    window.addEventListener('resize',resize);
    if(window.ResizeObserver) new ResizeObserver(resize).observe(canvas);
}

window.selectRig=async name=>{
    resetMotion();
    const token=++generation;
    document.title='Loading';
    status.textContent='Loading character…';
    try {
        if(!renderer) init();
        if(model){
            scene.remove(model);
            dispose(model);
            model=null;
            renderer.clear();
        }
        const loaded=await new GLTFLoader().loadAsync(name+'.glb');
        if(token!==generation){dispose(loaded.scene);return}
        model=loaded.scene;
        bones={}; rest=new Map();
        model.traverse(o=>{
            if(o.isBone){bones[o.name]=o;rest.set(o,o.quaternion.clone())}
            if(o.isSkinnedMesh) o.frustumCulled=false;
        });
        if(name==='Mallow'){
            Object.assign(bones,{pelvis:bones.Hips,chest:bones.UpperChest,head:bones.Head,
                                 midSpine:bones.Spine});
            for(const side of ['L','R']){
                const ankle=bones['Foot'+side];
                // The toe pivot lies below the ankle. Use the sole's horizontal
                // bind direction to avoid pointing the toes upward at rest.
                ankle.userData.sole=new Vector3(0,0,1).applyQuaternion(
                    ankle.getWorldQuaternion(new Quaternion()).invert());
                bones['ankle'+side]=ankle;
                for(const [key,source] of Object.entries({upper_arm:'UpperArm',forearm:'Forearm',hand:'Hand',thigh:'Thigh',shin:'Shin',foot:'Foot'})){
                    bones[key+side]=bones[source+side];
                }
            }
        }
        model.updateMatrixWorld(true);
        if(!bones.pelvis || !bones.upper_armL) throw Error('Invalid rig');
        const bounds=new Box3().setFromObject(model,true);
        const center=bones.pelvis.getWorldPosition(new Vector3());
        radius=(name==="Sky_Pilot"?1.56:1.24)*Math.max(bounds.max.y-center.y,center.y-bounds.min.y,
                             bounds.max.x-center.x,center.x-bounds.min.x);
        topY=bounds.max.y-center.y;
        if(name==='Mallow')radius=topY*1.10;
        model.position.sub(center);
        yaw=0;
        scene.add(model);
        resize();
        document.title='Ready';
    } catch(e){
        if(token!==generation) return;
        console.error(e);
        model=null;
        status.textContent='3D preview unavailable. Choose Skeleton.';
        document.title='Error';
    }
};

// BODY25 coordinates are hip-relative and Y-up. Derive twist from the left/right
// axis so a handstand rotates the whole rig, including its local joint frames.
function orient(bone,across,up){
    if(!across || !up || across.lengthSq()<.001 || up.lengthSq()<.001)return;
    if(Math.abs(across.clone().normalize().dot(up.clone().normalize()))>.97)return;
    const y=up.clone().normalize(), z=across.clone().cross(y);
    if(z.lengthSq()<1e-6) return;
    z.normalize();
    const x=y.clone().cross(z);
    const target=new Quaternion().setFromRotationMatrix(new Matrix4().makeBasis(x,y,z));
    const local=bone.parent.getWorldQuaternion(new Quaternion()).invert().multiply(target);
    // A pair of noisy ear or shoulder measurements must not turn a joint backwards.
    if(bone!==bones.pelvis){
        const bind=rest.get(bone);
        const limit=bone===bones.head?1.12:1.25;
        if(bind.angleTo(local)>limit) local.copy(bind.clone().rotateTowards(local,limit));
    }
    bone.quaternion.copy(local);
    solved.add(bone);
}
function aim(bone,child,dir){
    if(!dir || dir.lengthSq()<1e-6) return;
    const local=dir.applyQuaternion(bone.getWorldQuaternion(new Quaternion()).invert());
    bone.quaternion.multiply(new Quaternion().setFromUnitVectors(child.position.clone().normalize(),local.normalize()));
    solved.add(bone);
}
function plantFoot(foot,axis){
    // Low-confidence or collapsed heel-to-toe observations leave the ankle
    // at its bind angle relative to the shin. Limit impossible ankle twists.
    if(!foot || !axis || axis.lengthSq()<.0036 || axis.lengthSq()>.20)return;
    const local=axis.normalize().applyQuaternion(foot.getWorldQuaternion(new Quaternion()).invert());
    const sole=foot.userData.sole;
    if(local.dot(sole)<-.35)return;
    const swing=new Quaternion().setFromUnitVectors(sole,local);
    const limited=new Quaternion().rotateTowards(swing,.95);
    foot.quaternion.multiply(limited);
}
const solved=new Set();
function draw(blend=1){
    solved.clear();
    if(!model) return;
    model.visible=pose!==null;
    status.textContent=model.visible?'':'No person tracked in this frame';
    for(const [bone,q] of rest) bone.quaternion.copy(q);
    if(pose){
        const p=pose.map(v=>v[3]>=.3?new Vector3(...v):null);
        const delta=(a,b)=>p[a]&&p[b]?p[b].clone().sub(p[a]):null;
        let up=delta(8,1);
        if((half || !up) && delta(2,5)){
            const across=delta(2,5);
            // If hips are outside the camera, infer roll from the shoulder line.
            up=new Vector3(-across.y,across.x,0);
            // A cropped full-body clip may still be inverted. Use the visible
            // face to disambiguate roll when the pelvis goes out of frame.
            const face=delta(1,0);
            if(!half && face && face.lengthSq()>.0025){
                if(up.dot(face)<0)up.negate();
            }else if(up.y<0)up.negate();
        }
        orient(bones.pelvis,half?delta(2,5):delta(9,12)||delta(2,5),up);
        orient(bones.chest,delta(2,5),up);
        if(bones.midSpine && solved.has(bones.chest)){
            // Share torso twist without changing the final shoulder orientation.
            const turn=rest.get(bones.chest).clone().invert().multiply(bones.chest.quaternion);
            const split=new Quaternion().slerp(turn,.38);
            bones.midSpine.quaternion.multiply(split);
            bones.chest.quaternion.premultiply(split.clone().invert());
            solved.add(bones.midSpine);
        }
        if(p[17] && p[18] && p[1]){
            const ears=p[17].clone().lerp(p[18],.5);
            orient(bones.head,delta(17,18),ears.sub(p[1]));
        }
        for(const [side,a,h] of [['R',2,9],['L',5,12]]){
            aim(bones['upper_arm'+side],bones['forearm'+side],delta(a,a+1));
            aim(bones['forearm'+side],bones['hand'+side],delta(a+1,a+2));
            if(half)continue;
            aim(bones['thigh'+side],bones['shin'+side],delta(h,h+1));
            aim(bones['shin'+side],bones['foot'+side],delta(h+1,h+2));
            plantFoot(bones['ankle'+side],side==='L'?delta(21,19):delta(24,22));
        }
    }
    for(const bone of [bones.pelvis,bones.midSpine,bones.chest,bones.head,...['L','R'].flatMap(side=>
        ['upper_arm','forearm','thigh','shin','ankle'].map(part=>bones[part+side]))]){
        if(!bone)continue;
        const last=previous.get(bone);
        if(last && pose && !solved.has(bone) && !bone.userData.sole)bone.quaternion.copy(last);
        if(last && blend<1)bone.quaternion.slerp(last,1-blend);
        previous.set(bone,bone.quaternion.clone());
    }
    scene.rotation.y=yaw;
    renderer.render(scene,camera);
    scene.rotation.y=0;
}
window.turn=()=>{yaw+=Math.PI/4;draw()};
window.setPose=joints=>{pose=joints;draw()};

// Interpolate only displayed frames. Export runs on its own fixed time grid.
window.queuePose=joints=>{
    if(exporting)return;
    cancelAnimationFrame(animation);
    pose=joints;
    const start=performance.now();
    let prior=0;
    const step=now=>{
        if(!model || exporting)return;
        const t=Math.min(1,Math.max(.20,(now-start)/85));
        draw((t-prior)/(1-prior));
        prior=t;
        if(t<1)animation=requestAnimationFrame(step);
    };
    animation=requestAnimationFrame(step);
};
// Render synchronously before WebGL discards its back buffer. The Android
// encoder asks for one frame at a time and supplies the presentation time.
const mirrorCanvas=document.createElement("canvas");
window.exportFrame=(points,mirror)=>{
    if(!model || document.title!=='Ready')return '';
    if(!exporting){
        resetMotion();
        exporting=true;
        renderer.setSize(640,640,false);
        frameCamera(1);
    }
    if(points || !previous.size)pose=points??undefined;
    draw();
    const source=renderer.domElement;
    if(!mirror)return source.toDataURL('image/jpeg',.94).split(',')[1];
    const copy=mirrorCanvas;
    copy.width=copy.height=640;
    const ctx=copy.getContext('2d');
    ctx.translate(640,0);
    ctx.scale(-1,1);
    ctx.drawImage(source,0,0);
    return copy.toDataURL('image/jpeg',.94).split(',')[1];
};
window.finishExport=()=>{resetMotion();exporting=false;resize()};

// Resample by capture time. Never blend across a lost observation or long stall.
window.sampleMovie=(a,b,t,mirror)=>{
    const gap=b.ms-a.ms;
    const u=gap>0 && gap<450?Math.min(1,Math.max(0,(t-a.ms)/gap)):0;
    const points=a.joints?.map((p,i)=>{
        const q=b.joints?.[i];
        if(!q || p[3]<.3 || q[3]<.3)return p;
        return p.map((x,k)=>x+u*(q[k]-x));
    });
    return window.exportFrame(points,mirror);
};
