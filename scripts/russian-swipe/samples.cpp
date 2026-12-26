#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <map>
#include <string>
#include <vector>

constexpr int T = 48, MAXLEN = 15;
struct Gesture {
    uint32_t index;
    uint16_t points;
    uint8_t layout, length;
};
struct Sample {
    __fp16 xy[T][3];
    uint16_t target[16];
};
static_assert(sizeof(Sample) == 320);
struct Center {
    float x, y;
};
constexpr Center anchors[2][3][2] = {
    {{{49.5, 92}, {1031, 92}}, {{49.5, 246}, {1031, 246}}, {{166, 400}, {914.5, 400}}},
    {{{45.5, 92}, {945.5, 92}}, {{45.5, 246}, {945.5, 246}}, {{135.5, 400}, {855.5, 400}}}};
Center canonical(float x, float y, int k) {
    const auto &g = anchors[k];
    float z = (y - 92) / 154;
    int a = z > 1 ? 1 : 0;
    float vx = 0;
    for (int r = a; r < a + 2; r++) {
        float f = (x - g[r][0].x) / (g[r][1].x - g[r][0].x);
        vx += (f - .5f) * (r == 2 ? 7.63f : 10.f) * (r == a ? 1.f - (z - a) : z - a);
    }
    return {vx, z - 1.f};
}
float dist(Center a, Center b) {
    float dx = a.x - b.x, dy = a.y - b.y;
    return std::sqrt(dx * dx + dy * dy);
}
int getLabel(const std::string &w, uint16_t *labels) {
    int n = 0;
    for (size_t i = 0; i < w.size();) {
        unsigned int a = (unsigned char)w[i++];
        if (a == '-')
            continue;
        if (a < 208 || a > 209 || i >= w.size())
            return 0;
        int code = (((a & 31) << 6) | (w[i++] & 63));
        if (code == 1105)
            code = 1077;
        int k = code - 1071;
        if (k < 1 || k > 32)
            return 0;
        if (n && labels[n] == k)
            continue;
        if (n >= MAXLEN)
            return 0;
        labels[++n] = k;
    }
    return n;
}
int main(int argc, char **argv) {
    if (argc != 4)
        return 2;
    FILE *raw = fopen(argv[1], "rb"), *out = fopen(argv[2], "wb");
    if (!raw || !out)
        return 3;
    int train = atoi(argv[3]);
    Gesture h;
    long total = 0, usable = 0, bad = 0, over = 0;
    std::map<std::string, int> counts;
    Sample s{};
    std::vector<int16_t> x, y;
    std::vector<int32_t> t;
    std::vector<Center> pts;
    std::vector<float> z;
    std::vector<float> ts;
    while (fread(&h, sizeof(h), 1, raw)) {
        total++;
        std::string w(h.length, '\0');
        if (fread(w.data(), 1, w.size(), raw) != w.size())
            return 4;
        int n = h.points;
        x.resize(n);
        y.resize(n);
        t.resize(n);
        if (int(fread(x.data(), 2, n, raw)) != n || int(fread(y.data(), 2, n, raw)) != n ||
            int(fread(t.data(), 4, n, raw)) != n)
            return 5;
        if (train)
            counts[w]++;
        s = {};
        int len = getLabel(w, s.target);
        if (n < 2 || len < 2) {
            bad++;
            if (train)
                continue;
        }
        pts.clear();
        ts.clear();
        z.clear();
        float axis = 0;
        for (int i = 0; i < n; ++i) {
            Center p = canonical(x[i], y[i], h.layout);
            if (!pts.empty()) {
                float ds = dist(p, pts.back());
                if (ds < .045f)
                    continue;
                axis += ds + .32f;
            }
            pts.push_back(p);
            ts.push_back(t[i]);
            z.push_back(axis);
        }
        if (axis < .5f || pts.size() < 3 || axis > 170) {
            over++;
            if (train)
                continue;
        }
        if (pts.size() >= 2) {
            int j = 1;
            for (int i = 0; i < T; i++) {
                float target = axis * i / (T - 1);
                while (j + 1 < int(pts.size()) && z[j] < target)
                    j++;
                float f = (target - z[j - 1]) / (z[j] - z[j - 1]);
                s.xy[i][0] = pts[j - 1].x + f * (pts[j].x - pts[j - 1].x);
                s.xy[i][1] = pts[j - 1].y + f * (pts[j].y - pts[j - 1].y);
                s.xy[i][2] = std::clamp((ts[j - 1] + f * (ts[j] - ts[j - 1])) * .001f, 0.f, 8.f);
            }
        }
        s.target[0] = len;
        if (fwrite(&s, sizeof(s), 1, out) != 1)
            return 7;
        usable++;
    }
    fclose(raw);
    fclose(out);
    if (train) {
        std::ofstream f(std::string(argv[2]) + ".freq");
        for (auto &it : counts)
            f << it.first << '\t' << it.second << '\n';
    }
    std::cout << "records " << total << " saved " << usable << " invalid label " << bad << " extreme " << over
              << " unique " << counts.size() << std::endl;
}
