package com.schematicmod;

import java.util.Arrays;

/** Small software 3D renderer for the preview (orthographic, depth buffered). Plain Java, safe on any thread. */
final class PreviewRaster {
	private PreviewRaster() {}

	static final class Tex {
		final int w, h, avg;
		final int[] argb;
		Tex(int w, int h, int[] argb) {
			this.w = w; this.h = h; this.argb = argb;
			long r = 0, g = 0, b = 0; int n = 0;
			for (int i = 0; i < w * h; i++) {
				int c = argb[i];
				if ((c >>> 24) < 25) continue;
				r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++;
			}
			avg = n == 0 ? 0xFF808080 : 0xFF000000 | (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
		}
	}

	/** Four corners (counter-clockwise seen from the front) in block units, with 0..1 texture coordinates. */
	record Quad(float[] pos, float[] uv, Tex tex, int tint, float shade, boolean translucent, int cullBit) {}

	/** hidden[i] has a bit set for each side of block i that is covered by a solid neighbour. */
	record Mesh(int sx, int sy, int sz, float[] x, float[] y, float[] z, Quad[][] quads, byte[] hidden) {}

	record Camera(double yaw, double pitch, double zoom, double panX, double panY) {}

	static int[] render(Mesh m, Camera cam, int w, int h) {
		int[] out = new int[w * h];
		float[] depth = new float[w * h];
		Arrays.fill(depth, -Float.MAX_VALUE);
		double cy = Math.cos(cam.yaw), sy = Math.sin(cam.yaw), cp = Math.cos(cam.pitch), sp = Math.sin(cam.pitch);
		double diag = Math.sqrt((double) m.sx * m.sx + (double) m.sy * m.sy + (double) m.sz * m.sz);
		float scale = (float) (Math.min(w, h) / Math.max(1.0, diag) * cam.zoom);
		// screen x, screen y (down) and depth (towards the viewer) as linear functions of the position
		float ax = (float) cy * scale, az = (float) -sy * scale;
		float bx = (float) (sp * sy) * scale, by = (float) -cp * scale, bz = (float) (sp * cy) * scale;
		float dx = (float) (cp * sy), dy = (float) sp, dz = (float) (cp * cy);
		float mx = m.sx / 2f, my = m.sy / 2f, mz = m.sz / 2f;
		float ox = (float) (w / 2.0 + cam.panX), oy = (float) (h / 2.0 + cam.panY);
		float margin = scale * 2;
		float[] px = new float[4], py = new float[4], pz = new float[4];

		for (int pass = 0; pass < 2; pass++) { // solid first, then see-through on top
			boolean trans = pass == 1;
			Integer[] order = null;
			int n = m.x.length;
			if (trans) { // back to front, only the blocks that have see-through faces
				int count = 0;
				Integer[] tmp = new Integer[n];
				for (int i = 0; i < n; i++) {
					for (Quad q : m.quads[i]) if (q.translucent) { tmp[count++] = i; break; }
				}
				order = Arrays.copyOf(tmp, count);
				Arrays.sort(order, (p, q) -> Float.compare(m.x[p] * dx + m.y[p] * dy + m.z[p] * dz,
						m.x[q] * dx + m.y[q] * dy + m.z[q] * dz));
				n = count;
			}
			for (int k = 0; k < n; k++) {
				int i = trans ? order[k] : k;
				float lx = m.x[i] - mx, ly = m.y[i] - my, lz = m.z[i] - mz;
				float ccx = lx + 0.5f, ccy = ly + 0.5f, ccz = lz + 0.5f;
				float scx = ox + ccx * ax + ccz * az, scy = oy + ccx * bx + ccy * by + ccz * bz;
				if (scx < -margin || scy < -margin || scx > w + margin || scy > h + margin) continue;
				for (Quad q : m.quads[i]) {
					if (q.translucent != trans || (m.hidden[i] & q.cullBit) != 0) continue;
					float[] p = q.pos;
					// back-face test from the quad's own normal
					float e1x = p[3] - p[0], e1y = p[4] - p[1], e1z = p[5] - p[2];
					float e2x = p[6] - p[0], e2y = p[7] - p[1], e2z = p[8] - p[2];
					if ((e1y * e2z - e1z * e2y) * dx + (e1z * e2x - e1x * e2z) * dy + (e1x * e2y - e1y * e2x) * dz <= 1e-6f) continue;
					for (int c = 0; c < 4; c++) {
						float vx = lx + p[c * 3], vy = ly + p[c * 3 + 1], vz = lz + p[c * 3 + 2];
						px[c] = ox + vx * ax + vz * az;
						py[c] = oy + vx * bx + vy * by + vz * bz;
						pz[c] = vx * dx + vy * dy + vz * dz;
					}
					if (scale < 1.5f) { // block is about a pixel: one dot is enough
						int ix = (int) ((px[0] + px[2]) / 2), iy = (int) ((py[0] + py[2]) / 2);
						float d = (pz[0] + pz[2]) / 2;
						if (ix >= 0 && iy >= 0 && ix < w && iy < h && d > depth[iy * w + ix]) {
							put(out, depth, iy * w + ix, d, q.tex.avg, q, trans);
						}
						continue;
					}
					triangle(out, depth, w, h, q, px, py, pz, 0, 1, 2, trans);
					triangle(out, depth, w, h, q, px, py, pz, 0, 2, 3, trans);
				}
			}
		}
		return out;
	}

	private static void triangle(int[] out, float[] depth, int w, int h, Quad q, float[] px, float[] py, float[] pz,
	                             int a, int b, int c, boolean trans) {
		float area = (px[b] - px[a]) * (py[c] - py[a]) - (py[b] - py[a]) * (px[c] - px[a]);
		if (Math.abs(area) < 1e-6f) return;
		int x0 = Math.max(0, (int) Math.floor(Math.min(px[a], Math.min(px[b], px[c]))));
		int x1 = Math.min(w - 1, (int) Math.ceil(Math.max(px[a], Math.max(px[b], px[c]))));
		int y0 = Math.max(0, (int) Math.floor(Math.min(py[a], Math.min(py[b], py[c]))));
		int y1 = Math.min(h - 1, (int) Math.ceil(Math.max(py[a], Math.max(py[b], py[c]))));
		Tex t = q.tex;
		float[] uv = q.uv;
		for (int y = y0; y <= y1; y++) {
			float cy = y + 0.5f;
			for (int x = x0; x <= x1; x++) {
				float cx = x + 0.5f;
				float wb = ((cx - px[a]) * (py[c] - py[a]) - (cy - py[a]) * (px[c] - px[a])) / area;
				float wc = ((px[b] - px[a]) * (cy - py[a]) - (py[b] - py[a]) * (cx - px[a])) / area;
				float wa = 1 - wb - wc;
				if (wa < -1e-4f || wb < -1e-4f || wc < -1e-4f) continue;
				int i = y * w + x;
				float d = wa * pz[a] + wb * pz[b] + wc * pz[c];
				if (d <= depth[i]) continue;
				float u = wa * uv[a * 2] + wb * uv[b * 2] + wc * uv[c * 2];
				float v = wa * uv[a * 2 + 1] + wb * uv[b * 2 + 1] + wc * uv[c * 2 + 1];
				int tx = Math.max(0, Math.min(t.w - 1, (int) (u * t.w)));
				int ty = Math.max(0, Math.min(t.h - 1, (int) (v * t.h)));
				put(out, depth, i, d, t.argb[ty * t.w + tx], q, trans);
			}
		}
	}

	private static void put(int[] out, float[] depth, int i, float d, int argb, Quad q, boolean trans) {
		int alpha = argb >>> 24;
		if (alpha < 25) return; // cut-out texture (leaves, flowers, doors)
		int r = (int) (((argb >> 16) & 255) * ((q.tint >> 16) & 255) / 255f * q.shade);
		int g = (int) (((argb >> 8) & 255) * ((q.tint >> 8) & 255) / 255f * q.shade);
		int b = (int) ((argb & 255) * (q.tint & 255) / 255f * q.shade);
		if (!trans) {
			depth[i] = d;
			out[i] = 0xFF000000 | r << 16 | g << 8 | b;
			return;
		}
		float sa = alpha / 255f;
		int under = out[i];
		float da = (under >>> 24) / 255f * (1 - sa);
		float oa = sa + da;
		out[i] = (int) (oa * 255) << 24
				| (int) ((r * sa + ((under >> 16) & 255) * da) / oa) << 16
				| (int) ((g * sa + ((under >> 8) & 255) * da) / oa) << 8
				| (int) ((b * sa + (under & 255) * da) / oa);
	}
}
