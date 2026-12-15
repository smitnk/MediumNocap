// Run from android-upstream after build_viewer.sh. Input is a CC0 ActionForge animation GLB.
import fs from 'node:fs';
import { AnimationMixer,Vector3 } from '../viewer/node_modules/three/build/three.module.js';
import { GLTFLoader } from '../viewer/node_modules/three/examples/jsm/loaders/GLTFLoader.js';
const data=fs.readFileSync(process.argv[2]);
const {scene,animations}=await new GLTFLoader().parseAsync(data.buffer.slice(data.byteOffset,data.byteOffset+data.length),'');
const mixer=new AnimationMixer(scene);
mixer.clipAction(animations[0]).play();
const pos=n=>scene.getObjectByName(n).getWorldPosition(new Vector3());
const frames=[];
for(let i=0;i<24;i++){
    mixer.setTime(i/12);
    const origin=pos('pelvis');
    const scale=.48/origin.distanceTo(pos('neck_01'));
    const point=n=>[...pos(n).sub(origin).multiplyScalar(scale).toArray().map(v=>+v.toFixed(5)),1];
    const points=['Head','neck_01','upperarm_r','lowerarm_r','hand_r','upperarm_l','lowerarm_l','hand_l','pelvis',
        'thigh_r','calf_r','foot_r','thigh_l','calf_l','foot_l'].map(point);
    while(points.length<25)points.push([0,0,0,0]);
    frames.push({ms:Math.round(i*1000/12),joints:points,observed:true});
}
console.log(JSON.stringify({frames,source:animations[0].name,duration:2000,mirror:false}));
