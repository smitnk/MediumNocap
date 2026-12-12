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

function resize(){
    if(!renderer) return;
    const {clientWidth:w,clientHeight:h}=renderer.domElement;
    if(!w || !h) return;
    // CSS fixes the canvas to the WebView. Resize only the backing buffer.
    renderer.setSize(w,h,false);
    const aspect=w/h;
    camera.right=radius*Math.max(1,aspect);
    camera.top=radius*Math.max(1,1/aspect);
    camera.left=-camera.right;
    camera.bottom=-camera.top;
    camera.updateProjectionMatrix();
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
    canvas.onpointerdown=e=>{start=e.clientX; canvas.setPointerCapture(e.pointerId)};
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
        if(!bones.pelvis || !bones.upper_armL) throw Error('Invalid rig');
        const bounds=new Box3().setFromObject(model,true);
        const center=bones.pelvis.getWorldPosition(new Vector3());
        radius=(name==="Sky_Pilot"?1.56:1.24)*Math.max(bounds.max.y-center.y,center.y-bounds.min.y,
                             bounds.max.x-center.x,center.x-bounds.min.x);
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
    if(!across || !up) return;
    const y=up.clone().normalize(), z=across.clone().cross(y);
    if(z.lengthSq()<1e-6) return;
    z.normalize();
    const x=y.clone().cross(z);
    const target=new Quaternion().setFromRotationMatrix(new Matrix4().makeBasis(x,y,z));
    bone.quaternion.copy(bone.parent.getWorldQuaternion(new Quaternion()).invert()).multiply(target);
}
function aim(bone,child,dir){
    if(!dir || dir.lengthSq()<1e-6) return;
    const local=dir.applyQuaternion(bone.getWorldQuaternion(new Quaternion()).invert());
    bone.quaternion.multiply(new Quaternion().setFromUnitVectors(child.position.clone().normalize(),local.normalize()));
}
function draw(){
    if(!model) return;
    model.visible=pose!==null;
    status.textContent=model.visible?'':'No person tracked in this frame';
    for(const [bone,q] of rest) bone.quaternion.copy(q);
    if(pose){
        const p=pose.map(v=>v[3]>=.3?new Vector3(...v):null);
        const delta=(a,b)=>p[a]&&p[b]?p[b].clone().sub(p[a]):null;
        const up=delta(8,1);
        orient(bones.pelvis,delta(9,12)||delta(2,5),up);
        orient(bones.chest,delta(2,5),up);
        if(p[17] && p[18] && p[1]){
            const ears=p[17].clone().lerp(p[18],.5);
            orient(bones.head,delta(17,18),ears.sub(p[1]));
        }
        for(const [side,a,h] of [['R',2,9],['L',5,12]]){
            aim(bones['upper_arm'+side],bones['forearm'+side],delta(a,a+1));
            aim(bones['forearm'+side],bones['hand'+side],delta(a+1,a+2));
            aim(bones['thigh'+side],bones['shin'+side],delta(h,h+1));
            aim(bones['shin'+side],bones['foot'+side],delta(h+1,h+2));
        }
    }
    scene.rotation.y=yaw;
    renderer.render(scene,camera);
    scene.rotation.y=0;
}
window.turn=()=>{yaw+=Math.PI/4;draw()};
window.setPose=joints=>{pose=joints;draw()};

// Coalesce Android timeline updates when software WebGL is slower than playback.
let pending=false;
window.queuePose=joints=>{
    pose=joints;
    if(!pending){
        pending=true;
        requestAnimationFrame(()=>{pending=false;draw()});
    }
};
