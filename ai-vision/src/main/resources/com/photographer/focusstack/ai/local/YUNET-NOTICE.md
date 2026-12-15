# Bundled YuNet landmark detector

The unmodified 232,589-byte `face_detection_yunet_2023mar.onnx` comes from
[OpenCV Zoo, revision 48b10fa](https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/face_detection_yunet).
The model directory carries the [MIT license](YUNET-LICENSE) of Shiqi Yu.
SHA-256 verified on 2026-12-15 against the Git LFS pointer
`8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4`.

Photographer runs the model on the application server through ONNX Runtime. The
portrait processor uses five landmarks per face for geometric registration.
