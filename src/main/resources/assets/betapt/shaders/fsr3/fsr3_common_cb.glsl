    {
                 ivec2 iRenderSize;
                 ivec2 iPreviousFrameRenderSize;
                 ivec2 iUpscaleSize;
                 ivec2 iPreviousFrameUpscaleSize;
                 ivec2 iMaxRenderSize;
                 ivec2 iMaxUpscaleSize;
                   vec4 fDeviceToViewDepth;
                   vec2 fJitter;
                   vec2 fPreviousFrameJitter;
                   vec2 fMotionVectorScale;
                   vec2 fDownscaleFactor;
                   vec2 fMotionVectorJitterCancellation;
                 float fTanHalfFOV;
                 float fJitterSequenceLength;
                 float fDeltaTime;
                 float fDeltaPreExposure;
                 float fViewSpaceToMetersFactor;
                 float fFrameIndex;
                 float fVelocityFactor;
                 float fReactivenessScale;
                 float fShadingChangeScale;
                 float fAccumulationAddedPerFrame;
                 float fMinDisocclusionAccumulation;
 } cbFSR3Upscaler;
         ivec2 RenderSize()
{
    return cbFSR3Upscaler . iRenderSize;
}
         ivec2 PreviousFrameRenderSize()
{
    return cbFSR3Upscaler . iPreviousFrameRenderSize;
}
         ivec2 MaxRenderSize()
{
    return cbFSR3Upscaler . iMaxRenderSize;
}
         ivec2 UpscaleSize()
{
    return cbFSR3Upscaler . iUpscaleSize;
}
         ivec2 PreviousFrameUpscaleSize()
{
    return cbFSR3Upscaler . iPreviousFrameUpscaleSize;
}
         ivec2 MaxUpscaleSize()
{
    return cbFSR3Upscaler . iMaxUpscaleSize;
}
           vec2 Jitter()
{
    return cbFSR3Upscaler . fJitter;
}
           vec2 PreviousFrameJitter()
{
    return cbFSR3Upscaler . fPreviousFrameJitter;
}
           vec4 DeviceToViewSpaceTransformFactors()
{
    return cbFSR3Upscaler . fDeviceToViewDepth;
}
           vec2 MotionVectorScale()
{
    return cbFSR3Upscaler . fMotionVectorScale;
}
           vec2 DownscaleFactor()
{
    return cbFSR3Upscaler . fDownscaleFactor;
}
           vec2 MotionVectorJitterCancellation()
{
    return cbFSR3Upscaler . fMotionVectorJitterCancellation;
}
         float TanHalfFoV()
{
    return cbFSR3Upscaler . fTanHalfFOV;
}
         float JitterSequenceLength()
{
    return cbFSR3Upscaler . fJitterSequenceLength;
}
         float DeltaTime()
{
    return cbFSR3Upscaler . fDeltaTime;
}
         float DeltaPreExposure()
{
    return cbFSR3Upscaler . fDeltaPreExposure;
}
         float ViewSpaceToMetersFactor()
{
    return cbFSR3Upscaler . fViewSpaceToMetersFactor;
}
         float FrameIndex()
{
    return cbFSR3Upscaler . fFrameIndex;
}
         float VelocityFactor()
{
    return cbFSR3Upscaler . fVelocityFactor;
}
         float AccumulationAddedPerFrame()
{
    return cbFSR3Upscaler . fAccumulationAddedPerFrame;
}
         float MinDisocclusionAccumulation()
{
    return cbFSR3Upscaler . fMinDisocclusionAccumulation;
}