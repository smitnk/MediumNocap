"""Read fixed-size NV21 frames from Android. No frame storage or network."""
import json
from pathlib import Path
import sys

import cv2
import numpy as np

sys.path.insert(0, '/opt')
from studio import body25, detect_frame


def run(assets, width, height, rotation, half=False):
    if not (0 < width <= 4096 and 0 < height <= 4096 and
            width % 2 == height % 2 == 0 and rotation in (0, 90, 180, 270)):
        raise ValueError('Unsupported camera format')
    sys.path.insert(0, str(assets))
    from mp_persondet import MPPersonDet
    from mp_pose import MPPose
    cv2.setNumThreads(2)
    detector = MPPersonDet(str(assets/'person_detection_mediapipe_2023mar.onnx'),scoreThreshold=.4)
    pose = MPPose(str(assets/'pose_estimation_mediapipe_2023mar.onnx'),confThreshold=.45)
    count = width*height*3//2
    last = None
    while True:
        data = sys.stdin.buffer.read(count)
        if not data:
            return
        if len(data) != count:
            raise EOFError('Incomplete camera frame')
        raw = np.frombuffer(data,np.uint8).reshape(height*3//2,width)
        frame = cv2.cvtColor(raw,cv2.COLOR_YUV2BGR_NV21)
        if rotation:
            frame = cv2.rotate(frame,{90:cv2.ROTATE_90_CLOCKWISE,180:cv2.ROTATE_180,
                                     270:cv2.ROTATE_90_COUNTERCLOCKWISE}[rotation])
        if max(width,height)>640:
            scale = 640/max(width,height)
            frame = cv2.resize(frame,None,fx=scale,fy=scale,interpolation=cv2.INTER_AREA)
        try:
            result, roi = detect_frame(detector,pose,frame,last)
            if half and (result is None or np.min(result[1][[11,12],3:5])<.3):
                # Give the detector space below a torso that reaches the camera edge.
                h,w=frame.shape[:2]
                padded=cv2.copyMakeBorder(frame,h//12,h//2,w//8,w//8,cv2.BORDER_CONSTANT)
                result,_=detect_frame(detector,pose,padded,None)
                roi=None
            last = roi if result is not None else None
            joints = body25(result[2],result[1]).tolist() if result is not None else None
            if half and joints is not None:
                if min(joints[2][3],joints[5][3])<.3:
                    joints=None
                else:
                    for k in (*range(9,15),*range(19,25)):
                        joints[k]=[0,0,0,0]
        except (cv2.error,ValueError):
            last = joints = None
        print('POSE '+json.dumps(joints,allow_nan=False),flush=True)


if __name__ == '__main__':
    run(Path(sys.argv[1]),*map(int,sys.argv[2:5]),half=sys.argv[5:]==["half"])
