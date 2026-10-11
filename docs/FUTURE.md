# What's next

Modded support (the old plan in this file) is done: the Beta PT Modpack runs IndustrialCraft 2, BuildCraft,
RedPower, Equivalent Exchange, The Aether and the Twilight Forest with the path tracer. What's left, roughly by value:

- **Where the rest of a Vulkan frame goes.** A Vulkan frame takes a few ms longer than its own GPU time. It isn't
  the hand-off to OpenGL: the modpack test timed GPU semaphores against a CPU wait and they came out the same
  (12.7 against 13.4 ms in the vanilla pack, 9.3 against 9.3 in the modpack). Next: time each part of the frame
  on the CPU (chunk hand-over, mobs, the OpenGL passes after the trace) to find it.
- **The crack on IndustrialCraft blocks** showed coloured garbage once while breaking them. The modpack test now
  breaks stone, copper ore and tin ore and compares each crack with stone's, with Beta's renderer and both tracers:
  on the RX 7900 XT all three match exactly. Not reproduced since; if it comes back, a screenshot with the texture
  pack in use would help.
- **Denoising in Vulkan.** Doing the temporal and spatial passes on the Vulkan side would cut the hand-off to one
  finished picture a frame.
- **Particles and rain** are drawn by Beta and lit by the tracer, not traced.
- **More GPUs.** Everything has been tested on one AMD RX 7900 XT. NVIDIA and Intel cards with Vulkan ray queries
  should work but haven't been tried.
