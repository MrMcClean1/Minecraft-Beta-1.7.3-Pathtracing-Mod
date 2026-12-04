struct FetchedBilinearSamples {
               vec4 fColor00;
               vec4 fColor10;
               vec4 fColor01;
               vec4 fColor11;
};
struct FetchedBicubicSamples {
               vec4 fColor00;
               vec4 fColor10;
               vec4 fColor20;
               vec4 fColor30;
               vec4 fColor01;
               vec4 fColor11;
               vec4 fColor21;
               vec4 fColor31;
               vec4 fColor02;
               vec4 fColor12;
               vec4 fColor22;
               vec4 fColor32;
               vec4 fColor03;
               vec4 fColor13;
               vec4 fColor23;
               vec4 fColor33;
};
           vec4 Linear(vec4 A, vec4 B, float t)
{
    return A +(B - A)* t;
}
           vec4 Bilinear(FetchedBilinearSamples BilinearSamples, vec2 fPxFrac)
{
               vec4 fColorX0 = Linear(BilinearSamples . fColor00, BilinearSamples . fColor10, fPxFrac . x);
               vec4 fColorX1 = Linear(BilinearSamples . fColor01, BilinearSamples . fColor11, fPxFrac . x);
               vec4 fColorXY = Linear(fColorX0, fColorX1, fPxFrac . y);
    return fColorXY;
}
         float Lanczos2NoClamp(float x)
{
    const float PI = 3.141592653589793f;
    return abs(x)< FSR3UPSCALER_EPSILON ? 1.f :(sin(PI * x)/(PI * x))*(sin(0.5f * PI * x)/(0.5f * PI * x));
}
         float Lanczos2(float x)
{
    x = ffxMin(abs(x), 2.0f);
    return Lanczos2NoClamp(x);
}
         float Lanczos2ApproxSqNoClamp(float x2)
{
             float a =(2.0f / 5.0f)* x2 - 1;
             float b =(1.0f / 4.0f)* x2 - 1;
    return((25.0f / 16.0f)* a * a -(25.0f / 16.0f - 1))*(b * b);
}
         float Lanczos2ApproxSq(float x2)
{
    x2 = ffxMin(x2, 4.0f);
    return Lanczos2ApproxSqNoClamp(x2);
}
         float Lanczos2ApproxNoClamp(float x)
{
    return Lanczos2ApproxSqNoClamp(x * x);
}
         float Lanczos2Approx(float x)
{
    return Lanczos2ApproxSq(x * x);
}
         float Lanczos2_UseLUT(float x)
{
    return SampleLanczos2Weight(abs(x));
}
           vec4 Lanczos2_UseLUT(vec4 fColor0, vec4 fColor1, vec4 fColor2, vec4 fColor3, float t)
{
             float fWeight0 = Lanczos2_UseLUT(- 1.f - t);
             float fWeight1 = Lanczos2_UseLUT(- 0.f - t);
             float fWeight2 = Lanczos2_UseLUT(+ 1.f - t);
             float fWeight3 = Lanczos2_UseLUT(+ 2.f - t);
    return(fWeight0 * fColor0 + fWeight1 * fColor1 + fWeight2 * fColor2 + fWeight3 * fColor3)/(fWeight0 + fWeight1 + fWeight2 + fWeight3);
}
           vec4 Lanczos2(vec4 fColor0, vec4 fColor1, vec4 fColor2, vec4 fColor3, float t)
{
             float fWeight0 = Lanczos2(- 1.f - t);
             float fWeight1 = Lanczos2(- 0.f - t);
             float fWeight2 = Lanczos2(+ 1.f - t);
             float fWeight3 = Lanczos2(+ 2.f - t);
    return(fWeight0 * fColor0 + fWeight1 * fColor1 + fWeight2 * fColor2 + fWeight3 * fColor3)/(fWeight0 + fWeight1 + fWeight2 + fWeight3);
}
           vec4 Lanczos2(FetchedBicubicSamples Samples, vec2 fPxFrac)
{
               vec4 fColorX0 = Lanczos2(Samples . fColor00, Samples . fColor10, Samples . fColor20, Samples . fColor30, fPxFrac . x);
               vec4 fColorX1 = Lanczos2(Samples . fColor01, Samples . fColor11, Samples . fColor21, Samples . fColor31, fPxFrac . x);
               vec4 fColorX2 = Lanczos2(Samples . fColor02, Samples . fColor12, Samples . fColor22, Samples . fColor32, fPxFrac . x);
               vec4 fColorX3 = Lanczos2(Samples . fColor03, Samples . fColor13, Samples . fColor23, Samples . fColor33, fPxFrac . x);
               vec4 fColorXY = Lanczos2(fColorX0, fColorX1, fColorX2, fColorX3, fPxFrac . y);
    const int iDeringingSampleCount = 4;
    const vec4 fDeringingSamples[4]= {
        Samples . fColor11,
        Samples . fColor21,
        Samples . fColor12,
        Samples . fColor22,
    };
               vec4 fDeringingMin = fDeringingSamples[0];
               vec4 fDeringingMax = fDeringingSamples[0];
    for(int iSampleIndex = 1;iSampleIndex < iDeringingSampleCount;++ iSampleIndex){
        fDeringingMin = ffxMin(fDeringingMin, fDeringingSamples[iSampleIndex]);
        fDeringingMax = ffxMax(fDeringingMax, fDeringingSamples[iSampleIndex]);
    }
    fColorXY = clamp(fColorXY, fDeringingMin, fDeringingMax);
    return fColorXY;
}
           vec4 Lanczos2LUT(FetchedBicubicSamples Samples, vec2 fPxFrac)
{
               vec4 fColorX0 = Lanczos2_UseLUT(Samples . fColor00, Samples . fColor10, Samples . fColor20, Samples . fColor30, fPxFrac . x);
               vec4 fColorX1 = Lanczos2_UseLUT(Samples . fColor01, Samples . fColor11, Samples . fColor21, Samples . fColor31, fPxFrac . x);
               vec4 fColorX2 = Lanczos2_UseLUT(Samples . fColor02, Samples . fColor12, Samples . fColor22, Samples . fColor32, fPxFrac . x);
               vec4 fColorX3 = Lanczos2_UseLUT(Samples . fColor03, Samples . fColor13, Samples . fColor23, Samples . fColor33, fPxFrac . x);
               vec4 fColorXY = Lanczos2_UseLUT(fColorX0, fColorX1, fColorX2, fColorX3, fPxFrac . y);
    const int iDeringingSampleCount = 4;
    const vec4 fDeringingSamples[4]= {
        Samples . fColor11,
        Samples . fColor21,
        Samples . fColor12,
        Samples . fColor22,
    };
               vec4 fDeringingMin = fDeringingSamples[0];
               vec4 fDeringingMax = fDeringingSamples[0];
    for(int iSampleIndex = 1;iSampleIndex < iDeringingSampleCount;++ iSampleIndex){
        fDeringingMin = ffxMin(fDeringingMin, fDeringingSamples[iSampleIndex]);
        fDeringingMax = ffxMax(fDeringingMax, fDeringingSamples[iSampleIndex]);
    }
    fColorXY = clamp(fColorXY, fDeringingMin, fDeringingMax);
    return fColorXY;
}
           vec4 Lanczos2Approx(vec4 fColor0, vec4 fColor1, vec4 fColor2, vec4 fColor3, float t)
{
             float fWeight0 = Lanczos2ApproxNoClamp(- 1.f - t);
             float fWeight1 = Lanczos2ApproxNoClamp(- 0.f - t);
             float fWeight2 = Lanczos2ApproxNoClamp(+ 1.f - t);
             float fWeight3 = Lanczos2ApproxNoClamp(+ 2.f - t);
    return(fWeight0 * fColor0 + fWeight1 * fColor1 + fWeight2 * fColor2 + fWeight3 * fColor3)/(fWeight0 + fWeight1 + fWeight2 + fWeight3);
}
           vec4 Lanczos2Approx(FetchedBicubicSamples Samples, vec2 fPxFrac)
{
               vec4 fColorX0 = Lanczos2Approx(Samples . fColor00, Samples . fColor10, Samples . fColor20, Samples . fColor30, fPxFrac . x);
               vec4 fColorX1 = Lanczos2Approx(Samples . fColor01, Samples . fColor11, Samples . fColor21, Samples . fColor31, fPxFrac . x);
               vec4 fColorX2 = Lanczos2Approx(Samples . fColor02, Samples . fColor12, Samples . fColor22, Samples . fColor32, fPxFrac . x);
               vec4 fColorX3 = Lanczos2Approx(Samples . fColor03, Samples . fColor13, Samples . fColor23, Samples . fColor33, fPxFrac . x);
               vec4 fColorXY = Lanczos2Approx(fColorX0, fColorX1, fColorX2, fColorX3, fPxFrac . y);
    const int iDeringingSampleCount = 4;
    const vec4 fDeringingSamples[4]= {
        Samples . fColor11,
        Samples . fColor21,
        Samples . fColor12,
        Samples . fColor22,
    };
               vec4 fDeringingMin = fDeringingSamples[0];
               vec4 fDeringingMax = fDeringingSamples[0];
    for(int iSampleIndex = 1;iSampleIndex < iDeringingSampleCount;++ iSampleIndex)
    {
        fDeringingMin = ffxMin(fDeringingMin, fDeringingSamples[iSampleIndex]);
        fDeringingMax = ffxMax(fDeringingMax, fDeringingSamples[iSampleIndex]);
    }
    fColorXY = clamp(fColorXY, fDeringingMin, fDeringingMax);
    return fColorXY;
}
         ivec2 ClampCoord(ivec2 iPxSample, ivec2 iPxOffset, ivec2 iTextureSize)
{
             ivec2 result = iPxSample + iPxOffset;
    result . x = ffxMax(1, ffxMin(result . x, iTextureSize . x - 2));
    result . y = ffxMax(1, ffxMin(result . y, iTextureSize . y - 2));
    return result;
}
void Deringing(RectificationBox clippingBox, inout vec3 fColor)
{
    fColor = clamp(fColor, clippingBox . aabbMin, clippingBox . aabbMax);
}
         float GetUpsampleLanczosWeight(vec2 fSrcSampleOffset, float fKernelWeight)
{
               vec2 fSrcSampleOffsetBiased = fSrcSampleOffset * fKernelWeight . xx;
             float fSampleWeight = Lanczos2ApproxSq(dot(fSrcSampleOffsetBiased, fSrcSampleOffsetBiased));
    return fSampleWeight;
}
         float ComputeMaxKernelWeight(const AccumulationPassCommonParams params, inout AccumulationPassData data){
    const float fKernelSizeBias = 1.0f +(1.0f / vec2(DownscaleFactor())- 1.0f). x;
    return ffxMin(float(1.99f), fKernelSizeBias);
}
           vec3 LoadPreparedColor(ivec2 iSamplePos)
{
    const vec3 fRgb = ffxMax(vec3(0, 0, 0), LoadInputColor(iSamplePos))* Exposure();
    const vec3 fPreparedYCoCg = RGBToYCoCg(fRgb);
    return fPreparedYCoCg;
}
void ComputeUpsampledColorAndWeight(const AccumulationPassCommonParams params, inout AccumulationPassData data)
{
    const vec2 fDstOutputPos = vec2(params . iPxHrPos)+ vec2(float(0.5f));
    const vec2 fSrcOutputPos = fDstOutputPos * DownscaleFactor();
    const ivec2 iSrcInputPos = ivec2(floor(fSrcOutputPos));
    const vec2 fSrcUnjitteredPos =(vec2(iSrcInputPos)+ vec2(0.5f, 0.5f))- Jitter();
    const vec2 fBaseSampleOffset = vec2(fSrcUnjitteredPos - fSrcOutputPos);
             ivec2 offsetTL;
    offsetTL . x =(fSrcUnjitteredPos . x > fSrcOutputPos . x)? int(- 2): int(- 1);
    offsetTL . y =(fSrcUnjitteredPos . y > fSrcOutputPos . y)? int(- 2): int(- 1);
    const bool bFlipRow = fSrcUnjitteredPos . y > fSrcOutputPos . y;
    const bool bFlipCol = fSrcUnjitteredPos . x > fSrcOutputPos . x;
    const vec2 fOffsetTL = vec2(offsetTL);
    const bool bIsInitialSample =(params . fAccumulation == 0.0f);
               vec3 fSamples[9];
           int iSampleIndex = 0;
    for(int row = 0;row < 3;row ++){
        for(int col = 0;col < 3;col ++){
            const ivec2 iSampleColRow = ivec2(bFlipCol ?(3 - col): col, bFlipRow ?(3 - row): row);
            const ivec2 iSrcSamplePos = ivec2(iSrcInputPos)+ offsetTL + iSampleColRow;
            const ivec2 iSampleCoord = ClampLoad(iSrcSamplePos, ivec2(0, 0), ivec2(RenderSize()));
            fSamples[iSampleIndex]= LoadPreparedColor(iSampleCoord);
            ++ iSampleIndex;
        }
    }
    const float fKernelBiasMax = ComputeMaxKernelWeight(params, data);
    const float fKernelBiasMin = ffxMax(1.0f,((1.0f + fKernelBiasMax)* 0.3f));
    const float fKernelBiasWeight =
        ffxMin(1.0f - params . fDisocclusion * 0.5f,
        ffxMin(1.0f - params . fShadingChange,
        ffxSaturate(data . fHistoryWeight * 5.0f)
        ));
    const float fKernelBias = ffxLerp(fKernelBiasMin, fKernelBiasMax, fKernelBiasWeight);
    iSampleIndex = 0;
    for(int row = 0;row < 3;row ++)
    {
        for(int col = 0;col < 3;col ++)
        {
            const ivec2 sampleColRow = ivec2(bFlipCol ?(3 - col): col, bFlipRow ?(3 - row): row);
            const vec2 fOffset = fOffsetTL + vec2(sampleColRow);
            const vec2 fSrcSampleOffset = fBaseSampleOffset + fOffset;
            const ivec2 iSrcSamplePos = ivec2(iSrcInputPos)+ ivec2(offsetTL)+ sampleColRow;
            const float fOnScreenFactor = float(IsOnScreen(ivec2(iSrcSamplePos), ivec2(RenderSize())));
            if(! bIsInitialSample)
            {
                const float fSampleWeight = fOnScreenFactor * float(GetUpsampleLanczosWeight(fSrcSampleOffset, fKernelBias));
                data . fUpsampledColor += fSamples[iSampleIndex]* fSampleWeight;
                data . fUpsampledWeight += fSampleWeight;
            }
            {
                const float fRectificationCurveBias = - 2.3f;
                const float fSrcSampleOffsetSq = dot(fSrcSampleOffset, fSrcSampleOffset);
                const float fBoxSampleWeight = exp(fRectificationCurveBias * fSrcSampleOffsetSq)* fOnScreenFactor;
                const bool bInitialSample =(row == 0)&&(col == 0);
                RectificationBoxAddSample(bInitialSample, data . clippingBox, fSamples[iSampleIndex], fBoxSampleWeight);
            }
            ++ iSampleIndex;
        }
    }
    RectificationBoxComputeVarianceBoxData(data . clippingBox);
    data . fUpsampledWeight *= float(data . fUpsampledWeight > FSR3UPSCALER_EPSILON);
    if(data . fUpsampledWeight > FSR3UPSCALER_EPSILON){
        data . fUpsampledColor = data . fUpsampledColor / data . fUpsampledWeight;
        data . fUpsampledWeight *= fAverageLanczosWeightPerFrame;
        Deringing(data . clippingBox, data . fUpsampledColor);
    }
    if(bIsInitialSample){
        data . fUpsampledColor = data . clippingBox . boxCenter;
        data . fUpsampledWeight = 1.0f;
        data . fHistoryWeight = 0.0f;
    }
}
           vec4 WrapHistory(ivec2 iPxSample)
{
    return LoadHistory(iPxSample);
}
                                                                 FetchedBicubicSamples FetchHistorySamples(ivec2 iPxSample, ivec2 iTextureSize){ FetchedBicubicSamples Samples;Samples . fColor00 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(- 1, - 1), iTextureSize)));Samples . fColor10 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 0, - 1), iTextureSize)));Samples . fColor20 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 1, - 1), iTextureSize)));Samples . fColor30 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 2, - 1), iTextureSize)));Samples . fColor01 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(- 1, + 0), iTextureSize)));Samples . fColor11 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 0, + 0), iTextureSize)));Samples . fColor21 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 1, + 0), iTextureSize)));Samples . fColor31 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 2, + 0), iTextureSize)));Samples . fColor02 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(- 1, + 1), iTextureSize)));Samples . fColor12 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 0, + 1), iTextureSize)));Samples . fColor22 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 1, + 1), iTextureSize)));Samples . fColor32 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 2, + 1), iTextureSize)));Samples . fColor03 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(- 1, + 2), iTextureSize)));Samples . fColor13 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 0, + 2), iTextureSize)));Samples . fColor23 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 1, + 2), iTextureSize)));Samples . fColor33 = vec4(WrapHistory(ClampCoord(iPxSample, ivec2(+ 2, + 2), iTextureSize)));return Samples;}
                                                                                                                                                         vec4 HistorySample(vec2 fUvSample, ivec2 iTextureSize){ vec2 fPxSample =(fUvSample * vec2(iTextureSize))- vec2(0.5f, 0.5f);vec2 fPxFrac = ffxFract(fPxSample);fPxSample . x = ffxMax(0.0f, ffxMin(float(iTextureSize . x - 1), fPxSample . x));fPxSample . y = ffxMax(0.0f, ffxMin(float(iTextureSize . y - 1), fPxSample . y));ivec2 iPxSample = ivec2(floor(fPxSample));vec4 fColorXY = vec4(Lanczos2(FetchHistorySamples(iPxSample, iTextureSize), fPxFrac));return fColorXY;}
           vec2 GetMotionVector(ivec2 iPxHrPos, vec2 fHrUv)
{
    const vec2 fDilatedMotionVector = LoadDilatedMotionVector(ivec2(fHrUv * RenderSize()));
    return fDilatedMotionVector;
}
void ComputeReprojectedUVs(inout AccumulationPassCommonParams params)
{
    params . fReprojectedHrUv = params . fHrUv + params . fMotionVector;
    params . bIsExistingSample = IsUvInside(params . fReprojectedHrUv);
}
void ReprojectHistoryColor(const AccumulationPassCommonParams params, inout AccumulationPassData data)
{
    const vec4 fReprojectedHistory = HistorySample(params . fReprojectedHrUv, PreviousFrameUpscaleSize());
    data . fHistoryColor = fReprojectedHistory . rgb;
    data . fHistoryColor *= DeltaPreExposure();
    data . fHistoryColor *= Exposure();
    data . fHistoryColor = RGBToYCoCg(data . fHistoryColor);
    data . fLock = fReprojectedHistory . w;
}
void Accumulate(const AccumulationPassCommonParams params, inout AccumulationPassData data)
{
    data . fHistoryWeight *= float(data . fHistoryWeight > FSR3UPSCALER_FP16_MIN);
    data . fHistoryWeight = ffxMax(FSR3UPSCALER_EPSILON, data . fHistoryWeight + data . fUpsampledWeight);
    const float fAlpha = ffxSaturate(data . fUpsampledWeight / data . fHistoryWeight);
    data . fHistoryColor = ffxLerp(data . fHistoryColor, data . fUpsampledColor, fAlpha);
    data . fHistoryColor = YCoCgToRGB(data . fHistoryColor);
}
void RectifyHistory(
    const AccumulationPassCommonParams params,
                      inout AccumulationPassData data
)
{
    const float f4kVelocityFactor = ffxSaturate(params . f4KVelocity / 20.0f);
    const float fDistanceFactor = ffxSaturate(0.75f - params . fFarthestDepthInMeters / 20.0f);
    const float fAccumulationFactor = 1.0f - params . fAccumulation;
    const float fReactiveFactor = ffxPow(params . fReactiveMask, 1.0f / 2.0f);
    const float fShadingChangeFactor = params . fShadingChange;
    const float fBoxScaleT = ffxMax(f4kVelocityFactor, ffxMax(fDistanceFactor, ffxMax(fAccumulationFactor, ffxMax(fReactiveFactor, fShadingChangeFactor))));
    const float fBoxScale = ffxLerp(3.0f, 1.0f, fBoxScaleT);
    const vec3 fScaledBoxVec = data . clippingBox . boxVec * vec3(1.7f, 1.0f, 1.0f)* fBoxScale;
    const vec3 fClampedScaledBoxVec = ffxMax(fScaledBoxVec, vec3(1.193e-7f, 1.193e-7f, 1.193e-7f));
    const vec3 fTransformedHistoryColor =(data . fHistoryColor - data . clippingBox . boxCenter)/ fClampedScaledBoxVec;
    if(length(fTransformedHistoryColor)> 1.f){
        const vec3 fClampedHistoryColor = normalize(fTransformedHistoryColor);
        const vec3 fFinalClampedHistoryColor =(fClampedHistoryColor * fScaledBoxVec)+ data . clippingBox . boxCenter;
        const float fHistoryContribution = ffxMax(params . fLumaInstabilityFactor, data . fLockContributionThisFrame)* params . fAccumulation *(1 - params . fDisocclusion);
        data . fHistoryColor = ffxLerp(fFinalClampedHistoryColor, data . fHistoryColor, ffxSaturate(fHistoryContribution));
    }
}
void UpdateLockStatus(AccumulationPassCommonParams params, inout AccumulationPassData data)
{
    data . fLock *= float(params . bIsNewSample == false);
    const float fLifetimeDecreaseFactor = ffxMax(ffxSaturate(params . fShadingChange), ffxMax(params . fReactiveMask, params . fDisocclusion));
    data . fLock = ffxMax(0.0f, data . fLock - fLifetimeDecreaseFactor * fLockMax);
    data . fLockContributionThisFrame = ffxSaturate(ffxSaturate(data . fLock - fLockThreshold)*(fLockMax - fLockThreshold));
    const float fNewLockIntensity = LoadRwNewLocks(params . iPxHrPos)*(1.0f - ffxMax(params . fShadingChange * 0, params . fReactiveMask));
    data . fLock = ffxMax(0.0f, ffxMin(data . fLock + fNewLockIntensity, fLockMax));
    const float fLifetimeDecrease =(0.1f / JitterSequenceLength())*(1.0f - fLifetimeDecreaseFactor);
    data . fLock = ffxMax(0.0f, data . fLock - fLifetimeDecrease);
    const vec2 fEstimatedUvNextFrame = params . fHrUv - params . fMotionVector;
    data . fLock *= float(IsUvInside(fEstimatedUvNextFrame)== true);
}
void ComputeBaseAccumulationWeight(const AccumulationPassCommonParams params, inout AccumulationPassData data)
{
             float fBaseAccumulation = params . fAccumulation;
    fBaseAccumulation = ffxMin(fBaseAccumulation, ffxLerp(fBaseAccumulation, 0.15f, ffxSaturate(ffxMax(0.0f,(params . f4KVelocity * VelocityFactor())/ 0.5f))));
    data . fHistoryWeight = fBaseAccumulation;
}
void InitPassData(ivec2 iPxHrPos, inout AccumulationPassCommonParams params, inout AccumulationPassData data)
{
    params . iPxHrPos = iPxHrPos;
    const vec2 fHrUv =(iPxHrPos + 0.5f)/ UpscaleSize();
    params . fHrUv = fHrUv;
    params . fLrUvJittered = fHrUv + Jitter()/ RenderSize();
    params . fLrUv_HwSampler = ClampUv(params . fLrUvJittered, RenderSize(), MaxRenderSize());
    params . fMotionVector = GetMotionVector(iPxHrPos, fHrUv);
    params . f4KVelocity = Get4KVelocity(params . fMotionVector);
    ComputeReprojectedUVs(params);
    const vec2 fLumaInstabilityUv_HW = ClampUv(fHrUv, RenderSize(), MaxRenderSize());
    params . fLumaInstabilityFactor = SampleLumaInstability(fLumaInstabilityUv_HW);
    const vec2 fFarthestDepthUv = ClampUv(params . fLrUvJittered, RenderSize()/ 2, GetFarthestDepthMip1ResourceDimensions());
    params . fFarthestDepthInMeters = SampleFarthestDepthMip1(fFarthestDepthUv);
    params . bIsNewSample =(params . bIsExistingSample == false || 0 == FrameIndex());
    const vec4 fDilatedReactiveMasks = SampleDilatedReactiveMasks(params . fLrUv_HwSampler);
    params . fReactiveMask = ffxSaturate(fDilatedReactiveMasks[REACTIVE]);
    params . fDisocclusion = ffxSaturate(fDilatedReactiveMasks[DISOCCLUSION]);
    params . fShadingChange = ffxSaturate(fDilatedReactiveMasks[SHADING_CHANGE]);
    params . fAccumulation = ffxSaturate(fDilatedReactiveMasks[ACCUMULAION]);
    params . fAccumulation *= float(round(params . fAccumulation * 100.0f)> 1.0f);
    data . fUpsampledColor = vec3(0.0f, 0.0f, 0.0f);
    data . fHistoryColor = vec3(0.0f, 0.0f, 0.0f);
    data . fHistoryWeight = 1.0f;
    data . fUpsampledWeight = 0.0f;
    data . fLock = 0.0f;
    data . fLockContributionThisFrame = 0.0f;
}
void Accumulate(ivec2 iPxHrPos)
{
    AccumulationPassCommonParams params;
    AccumulationPassData data;
    InitPassData(iPxHrPos, params, data);
    if(params . bIsExistingSample && ! params . bIsNewSample){
        ReprojectHistoryColor(params, data);
    }
    UpdateLockStatus(params, data);
    ComputeBaseAccumulationWeight(params, data);
    ComputeUpsampledColorAndWeight(params, data);
    RectifyHistory(params, data);
    Accumulate(params, data);
    data . fHistoryColor /= Exposure();
    data . fHistoryColor = ffxMax(data . fHistoryColor, vec3(0.0f, 0.0f, 0.0f));
    StoreInternalColorAndWeight(iPxHrPos, vec4(data . fHistoryColor, data . fLock));