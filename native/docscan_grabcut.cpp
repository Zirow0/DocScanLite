#include "docscan_grabcut.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
#include <numeric>
#include <queue>
#include <vector>

namespace {

struct Point2f {
    float x = 0.f;
    float y = 0.f;
};

struct Vec3f {
    float r = 0.f;
    float g = 0.f;
    float b = 0.f;
};

// ---------------------------------------------------------------------------
// 5-component 3D RGB Gaussian Mixture Model (OpenCV-compatible Orchard-Bouman)
// ---------------------------------------------------------------------------
struct GMM {
    static constexpr int K = 5;
    double weight[K]{};
    double mean[K][3]{};
    double invCov[K][3][3]{};
    double detCov[K]{};

    double logProb(int k, double r, double g, double b) const {
        if (weight[k] <= 1e-12 || detCov[k] <= 1e-12) return 0.0;
        const double dr = r - mean[k][0];
        const double dg = g - mean[k][1];
        const double db = b - mean[k][2];
        const double* m = &invCov[k][0][0];
        const double mult = dr * (m[0] * dr + m[1] * dg + m[2] * db) +
                            dg * (m[3] * dr + m[4] * dg + m[5] * db) +
                            db * (m[6] * dr + m[7] * dg + m[8] * db);
        return (weight[k] / std::sqrt(detCov[k])) * std::exp(-0.5 * mult);
    }

    double operator()(double r, double g, double b) const {
        double sum = 0.0;
        for (int k = 0; k < K; ++k) {
            sum += logProb(k, r, g, b);
        }
        return sum;
    }

    int whichComponent(double r, double g, double b) const {
        int best = 0;
        double bestP = -1.0;
        for (int k = 0; k < K; ++k) {
            const double p = logProb(k, r, g, b);
            if (p > bestP) {
                bestP = p;
                best = k;
            }
        }
        return best;
    }

    void fit(const std::vector<Vec3f>& samples, std::vector<int>& compIdx) {
        const size_t n = samples.size();
        std::memset(weight, 0, sizeof(weight));
        std::memset(mean, 0, sizeof(mean));
        std::memset(invCov, 0, sizeof(invCov));
        std::memset(detCov, 0, sizeof(detCov));
        if (n == 0) return;

        if (compIdx.size() != n) {
            // Orchard-Bouman binary split initialization (deterministic & fast)
            compIdx.assign(n, 0);
            int numComps = 1;
            while (numComps < K) {
                // Find component with largest trace/variance
                int splitK = 0;
                double maxVar = -1.0;
                int splitAxis = 0;
                double splitVal = 0.0;

                for (int k = 0; k < numComps; ++k) {
                    double cnt = 0.0;
                    double mu[3]{0, 0, 0};
                    for (size_t i = 0; i < n; ++i) {
                        if (compIdx[i] == k) {
                            mu[0] += samples[i].r;
                            mu[1] += samples[i].g;
                            mu[2] += samples[i].b;
                            cnt += 1.0;
                        }
                    }
                    if (cnt < 2.0) continue;
                    mu[0] /= cnt;
                    mu[1] /= cnt;
                    mu[2] /= cnt;

                    double var[3]{0, 0, 0};
                    for (size_t i = 0; i < n; ++i) {
                        if (compIdx[i] == k) {
                            const double dr = samples[i].r - mu[0];
                            const double dg = samples[i].g - mu[1];
                            const double db = samples[i].b - mu[2];
                            var[0] += dr * dr;
                            var[1] += dg * dg;
                            var[2] += db * db;
                        }
                    }
                    for (int c = 0; c < 3; ++c) {
                        if (var[c] > maxVar) {
                            maxVar = var[c];
                            splitK = k;
                            splitAxis = c;
                            splitVal = mu[c];
                        }
                    }
                }
                if (maxVar <= 1e-6) break;
                for (size_t i = 0; i < n; ++i) {
                    if (compIdx[i] == splitK) {
                        const float v = (splitAxis == 0) ? samples[i].r : (splitAxis == 1 ? samples[i].g : samples[i].b);
                        if (v > splitVal) compIdx[i] = numComps;
                    }
                }
                numComps++;
            }
        }

        // Accumulate sums and covariances
        double counts[K]{0, 0, 0, 0, 0};
        double sums[K][3]{};
        double prods[K][3][3]{};

        for (size_t i = 0; i < n; ++i) {
            const int k = compIdx[i];
            if (k < 0 || k >= K) continue;
            const double r = samples[i].r;
            const double g = samples[i].g;
            const double b = samples[i].b;
            counts[k] += 1.0;
            sums[k][0] += r; sums[k][1] += g; sums[k][2] += b;
            prods[k][0][0] += r * r; prods[k][0][1] += r * g; prods[k][0][2] += r * b;
            prods[k][1][1] += g * g; prods[k][1][2] += g * b;
            prods[k][2][2] += b * b;
        }

        const double total = static_cast<double>(n);
        for (int k = 0; k < K; ++k) {
            if (counts[k] < 1.0) {
                weight[k] = 0.0;
                detCov[k] = 0.0;
                continue;
            }
            const double invC = 1.0 / counts[k];
            weight[k] = counts[k] / total;
            mean[k][0] = sums[k][0] * invC;
            mean[k][1] = sums[k][1] * invC;
            mean[k][2] = sums[k][2] * invC;

            double cov[3][3]{};
            cov[0][0] = prods[k][0][0] * invC - mean[k][0] * mean[k][0];
            cov[0][1] = prods[k][0][1] * invC - mean[k][0] * mean[k][1];
            cov[0][2] = prods[k][0][2] * invC - mean[k][0] * mean[k][2];
            cov[1][1] = prods[k][1][1] * invC - mean[k][1] * mean[k][1];
            cov[1][2] = prods[k][1][2] * invC - mean[k][1] * mean[k][2];
            cov[2][2] = prods[k][2][2] * invC - mean[k][2] * mean[k][2];
            cov[1][0] = cov[0][1];
            cov[2][0] = cov[0][2];
            cov[2][1] = cov[1][2];

            // Regularize diagonal to guarantee positive definiteness
            cov[0][0] += 0.01;
            cov[1][1] += 0.01;
            cov[2][2] += 0.01;

            double det = cov[0][0] * (cov[1][1] * cov[2][2] - cov[1][2] * cov[2][1]) -
                         cov[0][1] * (cov[1][0] * cov[2][2] - cov[1][2] * cov[2][0]) +
                         cov[0][2] * (cov[1][0] * cov[2][1] - cov[1][1] * cov[2][0]);

            if (det <= 1e-6) {
                cov[0][0] += 1.0;
                cov[1][1] += 1.0;
                cov[2][2] += 1.0;
                det = cov[0][0] * (cov[1][1] * cov[2][2] - cov[1][2] * cov[2][1]) -
                      cov[0][1] * (cov[1][0] * cov[2][2] - cov[1][2] * cov[2][0]) +
                      cov[0][2] * (cov[1][0] * cov[2][1] - cov[1][1] * cov[2][0]);
            }

            detCov[k] = det;
            const double invD = 1.0 / det;
            invCov[k][0][0] = (cov[1][1] * cov[2][2] - cov[1][2] * cov[2][1]) * invD;
            invCov[k][0][1] = (cov[0][2] * cov[2][1] - cov[0][1] * cov[2][2]) * invD;
            invCov[k][0][2] = (cov[0][1] * cov[1][2] - cov[0][2] * cov[1][1]) * invD;
            invCov[k][1][0] = (cov[1][2] * cov[2][0] - cov[1][0] * cov[2][2]) * invD;
            invCov[k][1][1] = (cov[0][0] * cov[2][2] - cov[0][2] * cov[2][0]) * invD;
            invCov[k][1][2] = (cov[0][2] * cov[1][0] - cov[0][0] * cov[1][2]) * invD;
            invCov[k][2][0] = (cov[1][0] * cov[2][1] - cov[1][1] * cov[2][0]) * invD;
            invCov[k][2][1] = (cov[0][1] * cov[2][0] - cov[0][0] * cov[2][1]) * invD;
            invCov[k][2][2] = (cov[0][0] * cov[1][1] - cov[0][1] * cov[1][0]) * invD;
        }
    }
};

// ---------------------------------------------------------------------------
// Fast Boykov-Kolmogorov style Max-Flow / Min-Cut solver for 2D grid graphs
// ---------------------------------------------------------------------------
class GCGraph {
public:
    struct Edge {
        int to;
        int rev;
        float cap;
    };

    explicit GCGraph(int numNodes)
        : n(numNodes),
          head(numNodes, -1),
          excess(numNodes, 0.f),
          dist(numNodes, 0),
          level(numNodes, -1),
          it(numNodes, 0),
          inSource(numNodes, 0) {}

    void addTermWeights(int i, float sourceW, float sinkW) {
        excess[i] += (sourceW - sinkW);
    }

    void addBidirectionalEdge(int u, int v, float cap) {
        if (cap <= 0.f) return;
        int uvIdx = static_cast<int>(edges.size());
        edges.push_back({v, head[u], cap});
        head[u] = uvIdx;
        int vuIdx = static_cast<int>(edges.size());
        edges.push_back({u, head[v], cap});
        head[v] = vuIdx;
    }

    // Fast grid-tuned Dinic solver on condensed terminal weights (no explicit S/T edge lists)
    void maxFlow() {
        // Use virtual source=n, sink=n+1 via two-phase BFS on nodes with excess>0 / excess<0
        std::vector<int> q;
        q.reserve(n);

        // Quick shortcut: push direct flow S->u->v->T along saturated edges first
        for (int iter = 0; iter < 120; ++iter) {
            std::fill(level.begin(), level.end(), -1);
            q.clear();
            bool anySinkReach = false;

            for (int i = 0; i < n; ++i) {
                if (excess[i] > 1e-4f) {
                    level[i] = 0;
                    q.push_back(i);
                }
            }
            if (q.empty()) break;

            size_t qh = 0;
            int sinkLevel = std::numeric_limits<int>::max();
            while (qh < q.size()) {
                int u = q[qh++];
                if (level[u] >= sinkLevel) break;
                if (excess[u] < -1e-4f) {
                    sinkLevel = level[u];
                    anySinkReach = true;
                    continue;
                }
                for (int e = head[u]; e != -1; e = edges[e].rev) {
                    if (edges[e].cap > 1e-4f) {
                        int v = edges[e].to;
                        if (level[v] == -1) {
                            level[v] = level[u] + 1;
                            q.push_back(v);
                        }
                    }
                }
            }
            if (!anySinkReach) break;

            std::copy(head.begin(), head.end(), it.begin());
            float totalPushed = 0.f;
            for (int i = 0; i < n; ++i) {
                if (excess[i] > 1e-4f) {
                    while (excess[i] > 1e-4f) {
                        float pushed = dfs(i, excess[i], sinkLevel);
                        if (pushed <= 1e-4f) break;
                        excess[i] -= pushed;
                        totalPushed += pushed;
                    }
                }
            }
            if (totalPushed <= 1e-3f) break;
        }

        // Compute final source side cut via BFS from nodes with remaining positive excess
        std::fill(inSource.begin(), inSource.end(), 0);
        q.clear();
        for (int i = 0; i < n; ++i) {
            if (excess[i] > 1e-4f) {
                inSource[i] = 1;
                q.push_back(i);
            }
        }
        size_t qh = 0;
        while (qh < q.size()) {
            int u = q[qh++];
            for (int e = head[u]; e != -1; e = edges[e].rev) {
                if (edges[e].cap > 1e-4f) {
                    int v = edges[e].to;
                    if (!inSource[v]) {
                        inSource[v] = 1;
                        q.push_back(v);
                    }
                }
            }
        }
    }

    bool isSource(int i) const { return inSource[i] != 0; }

private:
    float dfs(int u, float pushed, int sinkLevel) {
        if (excess[u] < -1e-4f) {
            float take = std::min(pushed, -excess[u]);
            excess[u] += take;
            return take;
        }
        if (level[u] >= sinkLevel) return 0.f;

        for (int& e = it[u]; e != -1; e = edges[e].rev) {
            if (edges[e].cap <= 1e-4f) continue;
            int v = edges[e].to;
            if (level[v] != level[u] + 1) continue;
            float tr = dfs(v, std::min(pushed, edges[e].cap), sinkLevel);
            if (tr > 1e-4f) {
                edges[e].cap -= tr;
                edges[e ^ 1].cap += tr;
                return tr;
            }
        }
        return 0.f;
    }

    int n;
    std::vector<int> head;
    std::vector<Edge> edges;
    std::vector<float> excess;
    std::vector<int> dist;
    std::vector<int> level;
    std::vector<int> it;
    std::vector<uint8_t> inSource;
};

// ---------------------------------------------------------------------------
// Fast image ops: area downscale, RGB morph close, binary morph, fillHoles
// ---------------------------------------------------------------------------
static std::vector<uint8_t> downscaleAreaRGB(
    const uint8_t* src, int sw, int sh, int dw, int dh
) {
    std::vector<uint8_t> dst(static_cast<size_t>(dw) * dh * 3);
    const float sx = static_cast<float>(sw) / static_cast<float>(dw);
    const float sy = static_cast<float>(sh) / static_cast<float>(dh);

    for (int y = 0; y < dh; ++y) {
        int y0 = static_cast<int>(y * sy);
        int y1 = std::min(sh, std::max(y0 + 1, static_cast<int>((y + 1) * sy)));
        for (int x = 0; x < dw; ++x) {
            int x0 = static_cast<int>(x * sx);
            int x1 = std::min(sw, std::max(x0 + 1, static_cast<int>((x + 1) * sx)));
            uint32_t sr = 0, sg = 0, sb = 0, cnt = 0;
            for (int yy = y0; yy < y1; ++yy) {
                const uint8_t* row = src + (static_cast<size_t>(yy) * sw) * 3;
                for (int xx = x0; xx < x1; ++xx) {
                    sr += row[xx * 3 + 0];
                    sg += row[xx * 3 + 1];
                    sb += row[xx * 3 + 2];
                    cnt++;
                }
            }
            size_t di = (static_cast<size_t>(y) * dw + x) * 3;
            dst[di + 0] = static_cast<uint8_t>(sr / cnt);
            dst[di + 1] = static_cast<uint8_t>(sg / cnt);
            dst[di + 2] = static_cast<uint8_t>(sb / cnt);
        }
    }
    return dst;
}

static void morphRGBSeparable(std::vector<uint8_t>& img, int w, int h, int radius, bool isDilate) {
    std::vector<uint8_t> tmp(img.size());
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            uint8_t vr = isDilate ? 0 : 255;
            uint8_t vg = vr, vb = vr;
            int x0 = std::max(0, x - radius);
            int x1 = std::min(w - 1, x + radius);
            for (int xx = x0; xx <= x1; ++xx) {
                size_t i = (static_cast<size_t>(y) * w + xx) * 3;
                if (isDilate) {
                    vr = std::max(vr, img[i]); vg = std::max(vg, img[i + 1]); vb = std::max(vb, img[i + 2]);
                } else {
                    vr = std::min(vr, img[i]); vg = std::min(vg, img[i + 1]); vb = std::min(vb, img[i + 2]);
                }
            }
            size_t di = (static_cast<size_t>(y) * w + x) * 3;
            tmp[di] = vr; tmp[di + 1] = vg; tmp[di + 2] = vb;
        }
    }
    for (int x = 0; x < w; ++x) {
        for (int y = 0; y < h; ++y) {
            uint8_t vr = isDilate ? 0 : 255;
            uint8_t vg = vr, vb = vr;
            int y0 = std::max(0, y - radius);
            int y1 = std::min(h - 1, y + radius);
            for (int yy = y0; yy <= y1; ++yy) {
                size_t i = (static_cast<size_t>(yy) * w + x) * 3;
                if (isDilate) {
                    vr = std::max(vr, tmp[i]); vg = std::max(vg, tmp[i + 1]); vb = std::max(vb, tmp[i + 2]);
                } else {
                    vr = std::min(vr, tmp[i]); vg = std::min(vg, tmp[i + 1]); vb = std::min(vb, tmp[i + 2]);
                }
            }
            size_t di = (static_cast<size_t>(y) * w + x) * 3;
            img[di] = vr; img[di + 1] = vg; img[di + 2] = vb;
        }
    }
}

static void morphBinarySeparable(std::vector<uint8_t>& m, int w, int h, int radius, bool isDilate) {
    std::vector<uint8_t> tmp(m.size(), 0);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            uint8_t val = isDilate ? 0 : 1;
            int x0 = std::max(0, x - radius);
            int x1 = std::min(w - 1, x + radius);
            for (int xx = x0; xx <= x1; ++xx) {
                if (isDilate) {
                    if (m[y * w + xx]) { val = 1; break; }
                } else {
                    if (!m[y * w + xx]) { val = 0; break; }
                }
            }
            tmp[y * w + x] = val;
        }
    }
    for (int x = 0; x < w; ++x) {
        for (int y = 0; y < h; ++y) {
            uint8_t val = isDilate ? 0 : 1;
            int y0 = std::max(0, y - radius);
            int y1 = std::min(h - 1, y + radius);
            for (int yy = y0; yy <= y1; ++yy) {
                if (isDilate) {
                    if (tmp[yy * w + x]) { val = 1; break; }
                } else {
                    if (!tmp[yy * w + x]) { val = 0; break; }
                }
            }
            m[y * w + x] = val;
        }
    }
}

static void keepLargestComponent(std::vector<uint8_t>& m, int w, int h) {
    std::vector<int> label(static_cast<size_t>(w) * h, 0);
    std::vector<int> q;
    q.reserve(static_cast<size_t>(w) * h / 2);
    int bestLabel = 0;
    size_t bestSize = 0;
    int curLabel = 0;

    for (int i = 0; i < w * h; ++i) {
        if (!m[i] || label[i]) continue;
        curLabel++;
        q.clear();
        q.push_back(i);
        label[i] = curLabel;
        size_t qh = 0;
        while (qh < q.size()) {
            int p = q[qh++];
            int x = p % w;
            int y = p / w;
            if (x > 0 && m[p - 1] && !label[p - 1]) { label[p - 1] = curLabel; q.push_back(p - 1); }
            if (x + 1 < w && m[p + 1] && !label[p + 1]) { label[p + 1] = curLabel; q.push_back(p + 1); }
            if (y > 0 && m[p - w] && !label[p - w]) { label[p - w] = curLabel; q.push_back(p - w); }
            if (y + 1 < h && m[p + w] && !label[p + w]) { label[p + w] = curLabel; q.push_back(p + w); }
        }
        if (q.size() > bestSize) {
            bestSize = q.size();
            bestLabel = curLabel;
        }
    }
    for (int i = 0; i < w * h; ++i) {
        m[i] = (label[i] == bestLabel && bestLabel > 0) ? 1 : 0;
    }
}

static void fillHoles(std::vector<uint8_t>& m, int w, int h) {
    std::vector<uint8_t> out(static_cast<size_t>(w) * h, 0);
    std::vector<int> q;
    q.reserve(static_cast<size_t>(w) * h / 2);

    auto push = [&](int x, int y) {
        int i = y * w + x;
        if (!m[i] && !out[i]) {
            out[i] = 1;
            q.push_back(i);
        }
    };

    for (int x = 0; x < w; ++x) { push(x, 0); push(x, h - 1); }
    for (int y = 1; y < h - 1; ++y) { push(0, y); push(w - 1, y); }

    size_t qh = 0;
    while (qh < q.size()) {
        int p = q[qh++];
        int x = p % w;
        int y = p / w;
        if (x > 0) push(x - 1, y);
        if (x + 1 < w) push(x + 1, y);
        if (y > 0) push(x, y - 1);
        if (y + 1 < h) push(x, y + 1);
    }
    for (int i = 0; i < w * h; ++i) {
        m[i] = out[i] ? 0 : 1;
    }
}

// ---------------------------------------------------------------------------
// Contour tracing & Cubic Bezier fitting on clean GrabCut mask
// ---------------------------------------------------------------------------
static std::vector<Point2f> traceLargestBoundary(const std::vector<uint8_t>& m, int w, int h) {
    // 8-neighbor Moore tracing on boundary pixels
    static const int DX[8] = {-1, -1, 0, 1, 1, 1, 0, -1};
    static const int DY[8] = {0, 1, 1, 1, 0, -1, -1, -1};

    // Find top-most foreground pixel
    int sx = -1, sy = -1;
    for (int y = 0; y < h && sx == -1; ++y) {
        for (int x = 0; x < w; ++x) {
            if (m[y * w + x]) { sx = x; sy = y; break; }
        }
    }
    if (sx == -1) return {};

    std::vector<Point2f> pts;
    pts.reserve(static_cast<size_t>(w + h) * 2);
    int cx = sx, cy = sy;
    int dir = 0;
    const int maxSteps = w * h * 2;
    for (int step = 0; step < maxSteps; ++step) {
        pts.push_back({static_cast<float>(cx), static_cast<float>(cy)});
        bool found = false;
        int startDir = (dir + 5) & 7;
        for (int k = 0; k < 8; ++k) {
            int nd = (startDir + k) & 7;
            int nx = cx + DX[nd];
            int ny = cy + DY[nd];
            if (nx >= 0 && nx < w && ny >= 0 && ny < h && m[ny * w + nx]) {
                cx = nx; cy = ny; dir = nd; found = true;
                break;
            }
        }
        if (!found) break;
        if (cx == sx && cy == sy && step > 10) break;
    }
    return pts;
}

static void fitCubicBezier(
    const std::vector<Point2f>& chain, Point2f p0, Point2f p3,
    Point2f& outP1, Point2f& outP2
) {
    if (chain.size() < 4) {
        outP1 = {p0.x + (p3.x - p0.x) / 3.f, p0.y + (p3.y - p0.y) / 3.f};
        outP2 = {p0.x + (p3.x - p0.x) * 2.f / 3.f, p0.y + (p3.y - p0.y) * 2.f / 3.f};
        return;
    }
    double c00 = 0, c01 = 0, c11 = 0, rx0 = 0, ry0 = 0, rx1 = 0, ry1 = 0;
    const size_t n = chain.size() - 1;
    for (size_t i = 1; i < n; ++i) {
        const double t = static_cast<double>(i) / static_cast<double>(n);
        const double u = 1.0 - t;
        const double a1 = 3.0 * u * u * t;
        const double a2 = 3.0 * u * t * t;
        const double b0 = u * u * u;
        const double b3 = t * t * t;
        const double px = chain[i].x - (b0 * p0.x + b3 * p3.x);
        const double py = chain[i].y - (b0 * p0.y + b3 * p3.y);
        c00 += a1 * a1;
        c01 += a1 * a2;
        c11 += a2 * a2;
        rx0 += a1 * px;
        ry0 += a1 * py;
        rx1 += a2 * px;
        ry1 += a2 * py;
    }
    const double det = c00 * c11 - c01 * c01;
    if (std::abs(det) < 1e-9) {
        outP1 = {p0.x + (p3.x - p0.x) / 3.f, p0.y + (p3.y - p0.y) / 3.f};
        outP2 = {p0.x + (p3.x - p0.x) * 2.f / 3.f, p0.y + (p3.y - p0.y) * 2.f / 3.f};
        return;
    }
    outP1 = {
        static_cast<float>((c11 * rx0 - c01 * rx1) / det),
        static_cast<float>((c11 * ry0 - c01 * ry1) / det)
    };
    outP2 = {
        static_cast<float>((c00 * rx1 - c01 * rx0) / det),
        static_cast<float>((c00 * ry1 - c01 * ry0) / det)
    };
}

} // namespace

// ---------------------------------------------------------------------------
// Public C API
// ---------------------------------------------------------------------------
extern "C" int docscan_detect_curved_rgb(
    const uint8_t* rgb,
    int width,
    int height,
    int maxDim,
    int iterations,
    float outBounds[24],
    float* outConf,
    uint8_t* outMask,
    int* outMaskW,
    int* outMaskH
) {
    if (!rgb || width < 16 || height < 16 || !outBounds) return -1;

    maxDim = std::clamp(maxDim, 96, 400);
    iterations = std::clamp(iterations, 1, 8);

    const float scale = static_cast<float>(maxDim) / static_cast<float>(std::max(width, height));
    const int w = std::max(16, static_cast<int>(std::lround(width * scale)));
    const int h = std::max(16, static_cast<int>(std::lround(height * scale)));
    const int nPix = w * h;

    // 1. Area downscale + light RGB morphological closing to erase thin text/table lines
    std::vector<uint8_t> img = downscaleAreaRGB(rgb, width, height, w, h);
    morphRGBSeparable(img, w, h, 2, true);
    morphRGBSeparable(img, w, h, 2, false);

    // 2. Compute GrabCut beta and 4+diag smoothness weights once
    constexpr float gamma = 50.0f;
    constexpr float lambda = 9.0f * gamma;
    double sumSq = 0.0;
    int countE = 0;

    auto diffSq = [&](int i, int j) -> double {
        const double dr = static_cast<double>(img[i * 3 + 0]) - img[j * 3 + 0];
        const double dg = static_cast<double>(img[i * 3 + 1]) - img[j * 3 + 1];
        const double db = static_cast<double>(img[i * 3 + 2]) - img[j * 3 + 2];
        return dr * dr + dg * dg + db * db;
    };

    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            int p = y * w + x;
            if (x > 0) { sumSq += diffSq(p, p - 1); countE++; }
            if (y > 0) { sumSq += diffSq(p, p - w); countE++; }
            if (x > 0 && y > 0) { sumSq += diffSq(p, p - w - 1); countE++; }
            if (x + 1 < w && y > 0) { sumSq += diffSq(p, p - w + 1); countE++; }
        }
    }
    const double beta = (sumSq > 1e-6 && countE > 0) ? (1.0 / (2.0 * (sumSq / countE))) : 0.0;

    std::vector<float> leftW(nPix, 0.f), upW(nPix, 0.f), ulW(nPix, 0.f), urW(nPix, 0.f);
    const float diagFactor = gamma / std::sqrt(2.0f);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            int p = y * w + x;
            if (x > 0) leftW[p] = static_cast<float>(gamma * std::exp(-beta * diffSq(p, p - 1)));
            if (y > 0) upW[p] = static_cast<float>(gamma * std::exp(-beta * diffSq(p, p - w)));
            if (x > 0 && y > 0) ulW[p] = static_cast<float>(diagFactor * std::exp(-beta * diffSq(p, p - w - 1)));
            if (x + 1 < w && y > 0) urW[p] = static_cast<float>(diagFactor * std::exp(-beta * diffSq(p, p - w + 1)));
        }
    }

    // 3. Initialize GrabCut labels: 0=BGD, 1=FGD, 2=PR_BGD, 3=PR_FGD
    const int mx = std::max(4, static_cast<int>(w * 0.04f));
    const int my = std::max(4, static_cast<int>(h * 0.04f));
    std::vector<uint8_t> mask(nPix, 0);
    for (int y = my; y < h - my; ++y) {
        for (int x = mx; x < w - mx; ++x) {
            mask[y * w + x] = 3; // PR_FGD
        }
    }

    GMM bgdGMM, fgdGMM;
    std::vector<int> bgdComp, fgdComp;
    std::vector<Vec3f> bgdSamples, fgdSamples;
    std::vector<int> compAssign(nPix, 0);

    bgdSamples.reserve(nPix);
    fgdSamples.reserve(nPix);

    // 4. Iterative EM + Min-Cut
    for (int it = 0; it < iterations; ++it) {
        bgdSamples.clear();
        fgdSamples.clear();
        bgdComp.clear();
        fgdComp.clear();

        if (it == 0) {
            for (int i = 0; i < nPix; ++i) {
                Vec3f c{static_cast<float>(img[i * 3]), static_cast<float>(img[i * 3 + 1]), static_cast<float>(img[i * 3 + 2])};
                if (mask[i] == 0 || mask[i] == 2) bgdSamples.push_back(c);
                else fgdSamples.push_back(c);
            }
            bgdGMM.fit(bgdSamples, bgdComp);
            fgdGMM.fit(fgdSamples, fgdComp);
        } else {
            for (int i = 0; i < nPix; ++i) {
                const double r = img[i * 3], g = img[i * 3 + 1], b = img[i * 3 + 2];
                const bool isBg = (mask[i] == 0 || mask[i] == 2);
                const int k = isBg ? bgdGMM.whichComponent(r, g, b) : fgdGMM.whichComponent(r, g, b);
                compAssign[i] = k;
                if (isBg) { bgdSamples.push_back({(float)r, (float)g, (float)b}); bgdComp.push_back(k); }
                else { fgdSamples.push_back({(float)r, (float)g, (float)b}); fgdComp.push_back(k); }
            }
            bgdGMM.fit(bgdSamples, bgdComp);
            fgdGMM.fit(fgdSamples, fgdComp);
        }

        GCGraph graph(nPix);
        for (int y = 0; y < h; ++y) {
            for (int x = 0; x < w; ++x) {
                int p = y * w + x;
                float fromS = 0.f, toT = 0.f;
                if (mask[p] == 2 || mask[p] == 3) {
                    const double r = img[p * 3], g = img[p * 3 + 1], b = img[p * 3 + 2];
                    fromS = static_cast<float>(-std::log(std::max(1e-12, bgdGMM(r, g, b))));
                    toT = static_cast<float>(-std::log(std::max(1e-12, fgdGMM(r, g, b))));
                } else if (mask[p] == 0) {
                    fromS = 0.f;
                    toT = lambda;
                } else {
                    fromS = lambda;
                    toT = 0.f;
                }
                graph.addTermWeights(p, fromS, toT);

                if (x > 0) graph.addBidirectionalEdge(p, p - 1, leftW[p]);
                if (y > 0) graph.addBidirectionalEdge(p, p - w, upW[p]);
                if (x > 0 && y > 0) graph.addBidirectionalEdge(p, p - w - 1, ulW[p]);
                if (x + 1 < w && y > 0) graph.addBidirectionalEdge(p, p - w + 1, urW[p]);
            }
        }

        graph.maxFlow();

        for (int i = 0; i < nPix; ++i) {
            if (mask[i] == 2 || mask[i] == 3) {
                mask[i] = graph.isSource(i) ? 3 : 2;
            }
        }
    }

    // 5. Post-process binary foreground mask
    std::vector<uint8_t> bin(nPix, 0);
    for (int i = 0; i < nPix; ++i) {
        bin[i] = (mask[i] == 1 || mask[i] == 3) ? 1 : 0;
    }
    morphBinarySeparable(bin, w, h, 3, true);
    morphBinarySeparable(bin, w, h, 3, false);
    morphBinarySeparable(bin, w, h, 2, false);
    morphBinarySeparable(bin, w, h, 2, true);
    keepLargestComponent(bin, w, h);
    fillHoles(bin, w, h);

    if (outMask && outMaskW && outMaskH) {
        *outMaskW = w;
        *outMaskH = h;
        for (int i = 0; i < nPix; ++i) outMask[i] = bin[i] ? 255 : 0;
    }

    // 6. Trace ordered boundary & extract 4 corners + 4 Cubic Bezier edges
    std::vector<Point2f> contour = traceLargestBoundary(bin, w, h);
    const float invS = 1.0f / scale;
    if (contour.size() < 24) {
        const float px = width * 0.05f, py = height * 0.05f;
        Point2f c[4] = {{px, py}, {width - px, py}, {width - px, height - py}, {px, height - py}};
        for (int i = 0; i < 4; ++i) { outBounds[i * 2] = c[i].x; outBounds[i * 2 + 1] = c[i].y; }
        for (int i = 0; i < 4; ++i) {
            Point2f a = c[i], b = c[(i + 1) % 4];
            outBounds[8 + i * 4 + 0] = a.x + (b.x - a.x) / 3.f;
            outBounds[8 + i * 4 + 1] = a.y + (b.y - a.y) / 3.f;
            outBounds[8 + i * 4 + 2] = a.x + (b.x - a.x) * 2.f / 3.f;
            outBounds[8 + i * 4 + 3] = a.y + (b.y - a.y) * 2.f / 3.f;
        }
        if (outConf) *outConf = 0.0f;
        return 0;
    }

    // Centroid + extreme diagonal corner indices (TL, TR, BR, BL)
    double cx = 0.0, cy = 0.0;
    for (const auto& p : contour) { cx += p.x; cy += p.y; }
    cx /= contour.size(); cy /= contour.size();

    int idxTL = 0, idxTR = 0, idxBR = 0, idxBL = 0;
    double minSum = 1e18, maxSum = -1e18, minDiff = 1e18, maxDiff = -1e18;
    for (int i = 0; i < static_cast<int>(contour.size()); ++i) {
        double dx = contour[i].x - cx;
        double dy = contour[i].y - cy;
        double sum = dx + dy;
        double diff = dx - dy;
        if (sum < minSum) { minSum = sum; idxTL = i; }
        if (sum > maxSum) { maxSum = sum; idxBR = i; }
        if (diff > maxDiff) { maxDiff = diff; idxTR = i; }
        if (diff < minDiff) { minDiff = diff; idxBL = i; }
    }

    int cornerIdx[4] = {idxTL, idxTR, idxBR, idxBL};
    Point2f corners[4];
    for (int i = 0; i < 4; ++i) {
        corners[i] = {contour[cornerIdx[i]].x * invS, contour[cornerIdx[i]].y * invS};
        outBounds[i * 2 + 0] = corners[i].x;
        outBounds[i * 2 + 1] = corners[i].y;
    }

    // Fit Cubic Bezier along the traced contour arc between consecutive corners
    const int m = static_cast<int>(contour.size());
    auto extractArc = [&](int iStart, int iEnd) -> std::vector<Point2f> {
        // Choose shorter direction along closed contour matching CW orientation
        int fwd = (iEnd - iStart + m) % m;
        int bwd = (iStart - iEnd + m) % m;
        std::vector<Point2f> arc;
        if (fwd <= bwd) {
            arc.reserve(fwd + 1);
            for (int k = 0; k <= fwd; ++k) {
                const auto& p = contour[(iStart + k) % m];
                arc.push_back({p.x * invS, p.y * invS});
            }
        } else {
            arc.reserve(bwd + 1);
            for (int k = 0; k <= bwd; ++k) {
                const auto& p = contour[(iStart - k + m) % m];
                arc.push_back({p.x * invS, p.y * invS});
            }
        }
        return arc;
    };

    for (int side = 0; side < 4; ++side) {
        auto arc = extractArc(cornerIdx[side], cornerIdx[(side + 1) % 4]);
        Point2f p1, p2;
        fitCubicBezier(arc, corners[side], corners[(side + 1) % 4], p1, p2);
        outBounds[8 + side * 4 + 0] = p1.x;
        outBounds[8 + side * 4 + 1] = p1.y;
        outBounds[8 + side * 4 + 2] = p2.x;
        outBounds[8 + side * 4 + 3] = p2.y;
    }

    if (outConf) {
        int fgCount = 0;
        for (uint8_t v : bin) fgCount += v;
        float areaRatio = static_cast<float>(fgCount) / static_cast<float>(nPix);
        *outConf = (areaRatio >= 0.15f && areaRatio <= 0.90f) ? 0.92f : 0.55f;
    }
    return 0;
}
