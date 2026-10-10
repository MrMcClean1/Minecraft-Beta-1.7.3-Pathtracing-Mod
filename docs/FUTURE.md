# What's next

Modded support (the old plan in this file) is done: the Beta PT Modpack runs IndustrialCraft 2, BuildCraft,
RedPower, Equivalent Exchange, The Aether and the Twilight Forest with the path tracer. What's left, roughly by value:

- **Vulkan hand-off cost.** A Vulkan frame takes longer than its own GPU time: the picture goes to OpenGL for the
  denoiser and FSR through shared images and semaphores, and on Windows each hand-off seems to cost a millisecond or
  two. The modpack test times the semaphore hand-off against a CPU wait ("Vulkan hand-off" in the Overworld part).
  If the hand-off is the cost, tracing frame N in Vulkan while OpenGL finishes frame N-1 (two sets of output images,
  the camera of the frame being finished passed along) would hide it.
- **Denoising in Vulkan.** Doing the temporal and spatial passes on the Vulkan side would cut the hand-off to one
  finished picture a frame.
- **Particles and rain** are drawn by Beta and lit by the tracer, not traced.
- **More GPUs.** Everything has been tested on one AMD RX 7900 XT. NVIDIA and Intel cards with Vulkan ray queries
  should work but haven't been tried.
