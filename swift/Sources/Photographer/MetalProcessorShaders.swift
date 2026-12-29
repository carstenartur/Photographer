#if canImport(Metal)
extension MetalProcessor {
    // SIMD4 uniforms keep the buffer layout identical on Swift and Metal.
    static let shaders = """
    #include <metal_stdlib>
    using namespace metal;

    // sensor = stored width, stored height, ring rows, black level.
    inline float siteValue(device const ushort *raw, uint4 sensor, int x, int y) {
        if (x < 0 || y < 0 || x >= int(sensor.x) || y >= int(sensor.y)) return 0.0f;
        uint p = (uint(y) % sensor.z) * sensor.x + uint(x);
        return max(0.0f, float(raw[p]) - float(sensor.w));
    }

    inline ushort encodeChannel(float v, bool srgb) {
        v = clamp(v, 0.0f, 1.0f);
        if (srgb) v = v <= 0.0031308f ? 12.92f * v : 1.055f * pow(v, 1.0f / 2.4f) - 0.055f;
        return ushort(floor(clamp(v, 0.0f, 1.0f) * 65535.0f + 0.5f));
    }

    kernel void developRGB(
        device const ushort *raw [[buffer(0)]], device ushort *output [[buffer(1)]],
        constant uint4 *shape [[buffer(2)]], constant float4 *color [[buffer(3)]],
        uint2 gid [[thread_position_in_grid]])
    {
        uint4 sensor = shape[0], format = shape[1], crop = shape[2];
        if (gid.x >= crop.w || gid.y >= shape[3].x) return;
        int x = int(crop.x + gid.x * crop.z), y = int(crop.y + gid.y * crop.z);
        float3 rgb;
        if (format.z == 3) {
            uint p = 3u * ((uint(y) % sensor.z) * sensor.x + uint(x));
            float3 stored = float3(raw[p], raw[p+1], raw[p+2]);
            rgb = max(float3(0.0f), stored - float(sensor.w));
        } else {
            bool redRow = (uint(y) & 1u) == format.y;
            bool redColumn = (uint(x) & 1u) == format.x;
            float mid = siteValue(raw, sensor, x, y);
            float across = siteValue(raw, sensor, x-1, y) + siteValue(raw, sensor, x+1, y);
            float along = siteValue(raw, sensor, x, y-1) + siteValue(raw, sensor, x, y+1);
            int nx = int(x > 0) + int(x+1 < int(sensor.x));
            int ny = int(y > 0) + int(y+1 < int(sensor.y));
            if (redRow != redColumn) {
                across /= float(max(nx, 1));
                along /= float(max(ny, 1));
                rgb = redRow ? float3(across, mid, along) : float3(along, mid, across);
            } else {
                float diagonal = siteValue(raw, sensor, x-1, y-1) + siteValue(raw, sensor, x+1, y-1)
                               + siteValue(raw, sensor, x-1, y+1) + siteValue(raw, sensor, x+1, y+1);
                diagonal /= float(max(nx*ny, 1));
                float green = (across + along) / float(max(nx+ny, 1));
                rgb = redRow ? float3(mid, green, diagonal) : float3(diagonal, green, mid);
            }
        }
        // Every interpolated component samples just one CFA colour. Apply
        // its gain once after averaging the individually black-clipped sites.
        rgb *= color[0].xyz;
        uint dest = 3u * (gid.y * crop.w + gid.x);
        output[dest] = encodeChannel(dot(color[1].xyz, rgb), format.w != 0u);
        output[dest+1] = encodeChannel(dot(color[2].xyz, rgb), format.w != 0u);
        output[dest+2] = encodeChannel(dot(color[3].xyz, rgb), format.w != 0u);
    }

    // Focus shape = [width, height, input origin, detail origin], valid
    // rectangle, [output origin, output rows, detail rows, frame index].
    inline float luminance(device const ushort *rgb, uint4 size, int x, int y) {
        uint p = 3u * ((uint(y) - size.z) * size.x + uint(x));
        uint weighted = 54u * uint(rgb[p]) + 183u * uint(rgb[p+1]) + 19u * uint(rgb[p+2]);
        return float(weighted) / (256.0f * 257.0f);
    }

    inline float response(device const ushort *rgb, uint4 size, uint4 valid, int x, int y, int radius) {
        int left = max(0, x-radius), right = min(int(size.x)-1, x+radius);
        int up = max(0, y-radius), down = min(int(size.y)-1, y+radius);
        if (left < int(valid.x) || right >= int(valid.y) ||
            up < int(valid.z) || down >= int(valid.w)) return 0.0f;
        float center = 2.0f * luminance(rgb, size, x, y);
        float dx = center - luminance(rgb, size, left, y) - luminance(rgb, size, right, y);
        float dy = center - luminance(rgb, size, x, up) - luminance(rgb, size, x, down);
        return abs(dx) + abs(dy);
    }

    kernel void focusDetail(
        device const ushort *rgb [[buffer(0)]], device float *scores [[buffer(1)]],
        constant uint4 *shape [[buffer(2)]], uint2 gid [[thread_position_in_grid]])
    {
        uint4 size = shape[0];
        if (gid.x >= size.x || gid.y >= shape[2].z) return;
        int x = int(gid.x), y = int(gid.y + size.w);
        scores[gid.y * size.x + gid.x] =
            0.65f * response(rgb, size, shape[1], x, y, 1)
          + 0.25f * response(rgb, size, shape[1], x, y, 2) / 4.0f
          + 0.10f * response(rgb, size, shape[1], x, y, 4) / 16.0f;
    }

    inline float windowExtent(int p, int radius, int length) {
        return float(min(length, p+radius+1) - max(0, p-radius));
    }

    // Separable sums avoid subtracting two large single-precision prefix sums.
    kernel void focusHorizontal(
        device const float *scores [[buffer(0)]], device float4 *sums [[buffer(1)]],
        constant uint4 *shape [[buffer(2)]], uint2 gid [[thread_position_in_grid]])
    {
        uint w = shape[0].x;
        if (gid.x >= w || gid.y >= shape[2].z) return;
        int x = int(gid.x);
        float3 total = float3(0.0f);
        for (int i = max(0, x-7); i <= min(x+7, int(w)-1); ++i) {
            float value = scores[gid.y * w + uint(i)];
            if (abs(i-x) <= 1) total.x += value;
            if (abs(i-x) <= 3) total.y += value;
            total.z += value;
        }
        sums[gid.y * w + gid.x] = float4(total, 0.0f);
    }

    kernel void focusMerge(
        device const float4 *sums [[buffer(0)]], device float *peak [[buffer(1)]],
        device float *runner [[buffer(2)]], device uchar *changed [[buffer(3)]],
        constant uint4 *shape [[buffer(4)]], uint2 gid [[thread_position_in_grid]])
    {
        uint4 size = shape[0], valid = shape[1], strip = shape[2];
        if (gid.x >= size.x || gid.y >= strip.y) return;
        uint p = gid.y * size.x + gid.x;
        changed[p] = 0;
        int x = int(gid.x), y = int(gid.y + strip.x);
        if (x < int(valid.x) || x >= int(valid.y) || y < int(valid.z) || y >= int(valid.w)) return;
        int w = int(size.x), h = int(size.y);
        float3 total = float3(0.0f);
        for (int i = max(0, y-7); i <= min(y+7, h-1); ++i) {
            float3 value = sums[(uint(i) - size.w) * size.x + gid.x].xyz;
            if (abs(i-y) <= 1) total.x += value.x;
            if (abs(i-y) <= 3) total.y += value.y;
            total.z += value.z;
        }
        total.x /= windowExtent(x, 1, w) * windowExtent(y, 1, h);
        total.y /= windowExtent(x, 3, w) * windowExtent(y, 3, h);
        total.z /= windowExtent(x, 7, w) * windowExtent(y, 7, h);
        float score = dot(total, float3(0.6f, 0.3f, 0.1f));
        if (strip.w == 1) {
            peak[p] = score;
        } else if (score > peak[p]) {
            runner[p] = peak[p];
            peak[p] = score;
            changed[p] = 1;
        } else {
            runner[p] = max(runner[p], score);
        }
    }
    """
}
#endif
