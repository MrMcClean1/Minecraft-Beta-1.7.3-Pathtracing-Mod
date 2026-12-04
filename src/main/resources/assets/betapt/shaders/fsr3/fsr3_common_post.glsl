}
           const float resetAutoExposureAverageSmoothing = 1e4f;
struct AccumulationPassCommonParams
{
             ivec2 iPxHrPos;
               vec2 fHrUv;
               vec2 fLrUvJittered;
               vec2 fLrUv_HwSampler;
               vec2 fMotionVector;
               vec2 fReprojectedHrUv;
             float f4KVelocity;
             float fDisocclusion;
             float fReactiveMask;
             float fShadingChange;
             float fAccumulation;
             float fLumaInstabilityFactor;
             float fFarthestDepthInMeters;
             bool bIsExistingSample;
             bool bIsNewSample;
};
         float Get4KVelocity(vec2 fMotionVector)
{
    return length(fMotionVector * vec2(3840.0f, 2160.0f));
}
struct RectificationBox
{
               vec3 boxCenter;
               vec3 boxVec;
               vec3 aabbMin;
               vec3 aabbMax;
             float fBoxCenterWeight;
};
struct AccumulationPassData
{
    RectificationBox clippingBox;
               vec3 fUpsampledColor;
             float fUpsampledWeight;
               vec3 fHistoryColor;
             float fHistoryWeight;
             float fLock;
             float fLockContributionThisFrame;
};
void RectificationBoxAddInitialSample(inout RectificationBox rectificationBox, const vec3 colorSample, const float fSampleWeight)
{
    rectificationBox . aabbMin = colorSample;
    rectificationBox . aabbMax = colorSample;
               vec3 weightedSample = colorSample * fSampleWeight;
    rectificationBox . boxCenter = weightedSample;
    rectificationBox . boxVec = colorSample * weightedSample;
    rectificationBox . fBoxCenterWeight = fSampleWeight;
}
void RectificationBoxAddSample(bool bInitialSample, inout RectificationBox rectificationBox, const vec3 colorSample, const float fSampleWeight)
{
    if(bInitialSample){
        RectificationBoxAddInitialSample(rectificationBox, colorSample, fSampleWeight);
    } else {
        rectificationBox . aabbMin = ffxMin(rectificationBox . aabbMin, colorSample);
        rectificationBox . aabbMax = ffxMax(rectificationBox . aabbMax, colorSample);
                   vec3 weightedSample = colorSample * fSampleWeight;
        rectificationBox . boxCenter += weightedSample;
        rectificationBox . boxVec += colorSample * weightedSample;
        rectificationBox . fBoxCenterWeight += fSampleWeight;
    }
}
void RectificationBoxComputeVarianceBoxData(inout RectificationBox rectificationBox)
{
    rectificationBox . fBoxCenterWeight =(abs(rectificationBox . fBoxCenterWeight)> float(FSR3UPSCALER_FP32_MIN)? rectificationBox . fBoxCenterWeight : float(1.f));
    rectificationBox . boxCenter /= rectificationBox . fBoxCenterWeight;
    rectificationBox . boxVec /= rectificationBox . fBoxCenterWeight;
               vec3 stdDev = sqrt(abs(rectificationBox . boxVec - rectificationBox . boxCenter * rectificationBox . boxCenter));
    rectificationBox . boxVec = stdDev;
}
           vec3 SafeRcp3(vec3 v)
{
    return(all(notEqual(v, vec3(0, 0, 0))))?(vec3(1, 1, 1)/ v): vec3(0, 0, 0);
}
         float MinDividedByMax(const float v0, const float v1, const float fOnZeroReturnValue)
{
    const float m = ffxMax(v0, v1);
    return m != 0 ? ffxMin(v0, v1)/ m : fOnZeroReturnValue;
}
         float MinDividedByMax(const float v0, const float v1)
{
    const float m = ffxMax(v0, v1);
    return m != 0 ? ffxMin(v0, v1)/ m : 0;
}
           vec3 YCoCgToRGB(vec3 fYCoCg)
{
               vec3 fRgb;
    fRgb = vec3(
        fYCoCg . x + fYCoCg . y - fYCoCg . z,
        fYCoCg . x + fYCoCg . z,
        fYCoCg . x - fYCoCg . y - fYCoCg . z);
    return fRgb;
}
           vec3 RGBToYCoCg(vec3 fRgb)
{
               vec3 fYCoCg;
    fYCoCg = vec3(
        0.25f * fRgb . r + 0.5f * fRgb . g + 0.25f * fRgb . b,
        0.5f * fRgb . r - 0.5f * fRgb . b,
        - 0.25f * fRgb . r + 0.5f * fRgb . g - 0.25f * fRgb . b);
    return fYCoCg;
}
         float RGBToLuma(vec3 fLinearRgb)
{
    return dot(fLinearRgb, vec3(0.2126f, 0.7152f, 0.0722f));
}
         float RGBToPerceivedLuma(vec3 fLinearRgb)
{
             float fLuminance = RGBToLuma(fLinearRgb);
             float fPercievedLuminance = 0;
    if(fLuminance <= 216.0f / 24389.0f){
        fPercievedLuminance = fLuminance *(24389.0f / 27.0f);
    }
    else {
        fPercievedLuminance = ffxPow(fLuminance, 1.0f / 3.0f)* 116.0f - 16.0f;
    }
    return fPercievedLuminance * 0.01f;
}
           vec3 Tonemap(vec3 fRgb)
{
    return fRgb /(ffxMax(ffxMax(0.f, fRgb . r), ffxMax(fRgb . g, fRgb . b))+ 1.f). xxx;
}
           vec3 InverseTonemap(vec3 fRgb)
{
    return fRgb / ffxMax(FSR3UPSCALER_TONEMAP_EPSILON, 1.f - ffxMax(fRgb . r, ffxMax(fRgb . g, fRgb . b))). xxx;
}
         bool IsUvInside(vec2 fUv)
{
    return(fUv . x >= 0.0f && fUv . x <= 1.0f)&&(fUv . y >= 0.0f && fUv . y <= 1.0f);
}
         ivec2 ClampLoad(ivec2 iPxSample, ivec2 iPxOffset, ivec2 iTextureSize)
{
             ivec2 result = iPxSample + iPxOffset;
    result . x = ffxMax(0, ffxMin(result . x, iTextureSize . x - 1));
    result . y = ffxMax(0, ffxMin(result . y, iTextureSize . y - 1));
    return result;
}
           vec2 ClampUv(vec2 fUv, ivec2 iTextureSize, ivec2 iResourceSize)
{
    const vec2 fSampleLocation = fUv * iTextureSize;
    const vec2 fClampedLocation = ffxMax(vec2(0.5f, 0.5f), ffxMin(fSampleLocation, vec2(iTextureSize)- vec2(0.5f, 0.5f)));
    const vec2 fClampedUv = fClampedLocation / vec2(iResourceSize);
    return fClampedUv;
}
         bool IsOnScreen(ivec2 pos, ivec2 size)
{
    return all(lessThan(uvec2(pos), uvec2(size)));
}
         float ComputeAutoExposureFromLavg(float Lavg)
{
    Lavg = exp(Lavg);
    const float S = 100.0f;
    const float K = 12.5f;
             float ExposureISO100 = log2((Lavg * S)/ K);
    const float q = 0.65f;
             float Lmax =(78.0f /(q * S))* ffxPow(2.0f, ExposureISO100);
    return 1.0f / Lmax;
}
         ivec2 ComputeHrPosFromLrPos(ivec2 iPxLrPos)
{
               vec2 fSrcJitteredPos = vec2(iPxLrPos)+ 0.5f - Jitter();
               vec2 fLrPosInHr =(fSrcJitteredPos / RenderSize())* UpscaleSize();
             ivec2 iPxHrPos = ivec2(floor(fLrPosInHr));
    return iPxHrPos;
}
           vec2 ComputeNdc(vec2 fPxPos, ivec2 iSize)
{
    return fPxPos / vec2(iSize)* vec2(2.0f, - 2.0f)+ vec2(- 1.0f, 1.0f);
}
         float GetViewSpaceDepth(float fDeviceDepth)
{
    const vec4 fDeviceToViewDepth = DeviceToViewSpaceTransformFactors();
    return(fDeviceToViewDepth[1]/(fDeviceDepth - fDeviceToViewDepth[0]));
}
         float GetViewSpaceDepthInMeters(float fDeviceDepth)
{
    return GetViewSpaceDepth(fDeviceDepth)* ViewSpaceToMetersFactor();
}
           vec3 GetViewSpacePosition(ivec2 iViewportPos, ivec2 iViewportSize, float fDeviceDepth)
{
    const vec4 fDeviceToViewDepth = DeviceToViewSpaceTransformFactors();
    const float Z = GetViewSpaceDepth(fDeviceDepth);
    const vec2 fNdcPos = ComputeNdc(iViewportPos, iViewportSize);
    const float X = fDeviceToViewDepth[2]* fNdcPos . x * Z;
    const float Y = fDeviceToViewDepth[3]* fNdcPos . y * Z;
    return vec3(X, Y, Z);
}
           vec3 GetViewSpacePositionInMeters(ivec2 iViewportPos, ivec2 iViewportSize, float fDeviceDepth)
{
    return GetViewSpacePosition(iViewportPos, iViewportSize, fDeviceDepth)* ViewSpaceToMetersFactor();
}
         float GetMaxDistanceInMeters()
{
    return GetViewSpaceDepth(1.0f)* ViewSpaceToMetersFactor();
}
struct BilinearSamplingData
{
             ivec2 iOffsets[4];
             float fWeights[4];
             ivec2 iBasePos;
};
BilinearSamplingData GetBilinearSamplingData(vec2 fUv, ivec2 iSize)
{
    BilinearSamplingData data;
               vec2 fPxSample =(fUv * iSize)- vec2(0.5f, 0.5f);
    data . iBasePos = ivec2(floor(fPxSample));
               vec2 fPxFrac = ffxFract(fPxSample);
    data . iOffsets[0]= ivec2(0, 0);
    data . iOffsets[1]= ivec2(1, 0);
    data . iOffsets[2]= ivec2(0, 1);
    data . iOffsets[3]= ivec2(1, 1);
    data . fWeights[0]=(1 - fPxFrac . x)*(1 - fPxFrac . y);
    data . fWeights[1]=(fPxFrac . x)*(1 - fPxFrac . y);
    data . fWeights[2]=(1 - fPxFrac . x)*(fPxFrac . y);
    data . fWeights[3]=(fPxFrac . x)*(fPxFrac . y);
    return data;
}
struct PlaneData
{
               vec3 fNormal;
             float fDistanceFromOrigin;
};
PlaneData GetPlaneFromPoints(vec3 fP0, vec3 fP1, vec3 fP2)
{
    PlaneData plane;
               vec3 v0 = fP0 - fP1;
               vec3 v1 = fP0 - fP2;
    plane . fNormal = normalize(cross(v0, v1));
    plane . fDistanceFromOrigin = - dot(fP0, plane . fNormal);
    return plane;
}
         float PointToPlaneDistance(PlaneData plane, vec3 fPoint)
{
    return abs(dot(plane . fNormal, fPoint)+ plane . fDistanceFromOrigin);
}