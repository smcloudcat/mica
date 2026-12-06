package com.mica.browser.ui;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/**
 * 线条图标库：在 0..1 的单位方框内绘制，调用方负责 scale。
 * 全部使用 stroke 方式绘制，保证任意尺寸清晰且风格统一。
 */
public final class Icons {

    public static final int BACK = 1, FORWARD = 2, CLOSE = 3, PLUS = 4, MENU = 5, TABS = 6,
            HOME = 7, STAR = 8, CLOCK = 9, DOWNLOAD = 10, SETTINGS = 11, SHIELD = 12,
            GLOBE = 13, REFRESH = 14, SHARE = 15, COPY = 16, SEARCH = 17, TRASH = 18,
            CHEVRON_DOWN = 19, CHEVRON_UP = 20, CHECK = 21, MOON = 22, DESKTOP = 23,
            MASK = 24, BOLT = 25, DNS = 26, PROXY = 27, LOCK = 28, BOOK = 29, GRID = 30,
            INFO = 31, STOP = 32, FULLSCREEN = 33, FONT = 34, PALETTE = 35, LINK = 36,
            SPEED = 37, WIFI = 38, ADD_TAB = 39, MORE_H = 40, IMAGE = 41, EDIT = 42,
            EXTERNAL = 43, SAVE = 44, FILTER = 45, UNLOCK = 46, SUN = 47, KEY = 48,
            PUZZLE = 49, CODE = 50, TERMINAL = 51, CUBE = 52, CLOUD_OFF = 53, READ = 54,
            WARNING = 55;

    private Icons() {}

    private static Path line(Path p, float x1, float y1, float x2, float y2) {
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        return p;
    }

    public static void draw(Canvas c, int type, Paint paint) {
        Path p = new Path();
        RectF r = new RectF();
        switch (type) {
            case BACK:
                p.moveTo(0.60f, 0.16f); p.lineTo(0.28f, 0.5f); p.lineTo(0.60f, 0.84f);
                break;
            case FORWARD:
                p.moveTo(0.40f, 0.16f); p.lineTo(0.72f, 0.5f); p.lineTo(0.40f, 0.84f);
                break;
            case CLOSE:
                line(p, 0.24f, 0.24f, 0.76f, 0.76f);
                line(p, 0.76f, 0.24f, 0.24f, 0.76f);
                break;
            case PLUS:
                line(p, 0.5f, 0.2f, 0.5f, 0.8f);
                line(p, 0.2f, 0.5f, 0.8f, 0.5f);
                break;
            case MENU:
                line(p, 0.5f, 0.18f, 0.5f, 0.19f);
                line(p, 0.5f, 0.49f, 0.5f, 0.50f);
                line(p, 0.5f, 0.80f, 0.5f, 0.81f);
                break;
            case MORE_H:
                line(p, 0.18f, 0.5f, 0.19f, 0.5f);
                line(p, 0.49f, 0.5f, 0.50f, 0.5f);
                line(p, 0.80f, 0.5f, 0.81f, 0.5f);
                break;
            case TABS:
                r.set(0.16f, 0.14f, 0.68f, 0.60f);
                p.addRoundRect(r, 0.10f, 0.10f, Path.Direction.CW);
                r.set(0.32f, 0.40f, 0.84f, 0.86f);
                p.addRoundRect(r, 0.10f, 0.10f, Path.Direction.CW);
                break;
            case ADD_TAB:
                r.set(0.14f, 0.14f, 0.74f, 0.74f);
                p.addRoundRect(r, 0.14f, 0.14f, Path.Direction.CW);
                line(p, 0.44f, 0.32f, 0.44f, 0.56f);
                line(p, 0.32f, 0.44f, 0.56f, 0.44f);
                break;
            case HOME:
                p.moveTo(0.14f, 0.48f);
                p.lineTo(0.5f, 0.16f);
                p.lineTo(0.86f, 0.48f);
                p.moveTo(0.24f, 0.44f);
                p.lineTo(0.24f, 0.84f);
                p.lineTo(0.76f, 0.84f);
                p.lineTo(0.76f, 0.44f);
                break;
            case STAR: {
                float cx = 0.5f, cy = 0.52f, R = 0.37f, r2 = 0.155f;
                for (int i = 0; i < 10; i++) {
                    double ang = -Math.PI / 2 + i * Math.PI / 5;
                    float rad = (i % 2 == 0) ? R : r2;
                    float x = (float) (cx + Math.cos(ang) * rad);
                    float y = (float) (cy + Math.sin(ang) * rad);
                    if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
                }
                p.close();
                break;
            }
            case CLOCK:
            case SPEED: {
                r.set(0.14f, 0.14f, 0.86f, 0.86f);
                p.addOval(r, Path.Direction.CW);
                line(p, 0.5f, 0.5f, 0.5f, 0.27f);
                line(p, 0.5f, 0.5f, 0.68f, 0.60f);
                break;
            }
            case DOWNLOAD:
                line(p, 0.5f, 0.16f, 0.5f, 0.62f);
                p.moveTo(0.32f, 0.46f); p.lineTo(0.5f, 0.64f); p.lineTo(0.68f, 0.46f);
                p.moveTo(0.20f, 0.80f); p.lineTo(0.80f, 0.80f);
                break;
            case SETTINGS: {
                r.set(0.30f, 0.30f, 0.70f, 0.70f);
                p.addOval(r, Path.Direction.CW);
                for (int i = 0; i < 8; i++) {
                    double ang = i * Math.PI / 4;
                    float x1 = (float) (0.5 + Math.cos(ang) * 0.34);
                    float y1 = (float) (0.5 + Math.sin(ang) * 0.34);
                    float x2 = (float) (0.5 + Math.cos(ang) * 0.46);
                    float y2 = (float) (0.5 + Math.sin(ang) * 0.46);
                    line(p, x1, y1, x2, y2);
                }
                break;
            }
            case SHIELD:
                p.moveTo(0.5f, 0.12f);
                p.lineTo(0.82f, 0.24f);
                p.lineTo(0.82f, 0.50f);
                p.cubicTo(0.82f, 0.70f, 0.66f, 0.83f, 0.5f, 0.89f);
                p.cubicTo(0.34f, 0.83f, 0.18f, 0.70f, 0.18f, 0.50f);
                p.lineTo(0.18f, 0.24f);
                p.close();
                break;
            case GLOBE:
                r.set(0.14f, 0.14f, 0.86f, 0.86f);
                p.addOval(r, Path.Direction.CW);
                line(p, 0.14f, 0.5f, 0.86f, 0.5f);
                r.set(0.32f, 0.14f, 0.68f, 0.86f);
                p.addOval(r, Path.Direction.CW);
                line(p, 0.20f, 0.30f, 0.80f, 0.30f);
                line(p, 0.20f, 0.70f, 0.80f, 0.70f);
                break;
            case WIFI: {
                for (int i = 0; i < 3; i++) {
                    float rad = 0.20f + i * 0.20f;
                    r.set(0.5f - rad, 0.72f - rad, 0.5f + rad, 0.72f + rad);
                    p.addArc(r, 210f, 120f);
                }
                r.set(0.44f, 0.66f, 0.56f, 0.78f);
                p.addOval(r, Path.Direction.CW);
                break;
            }
            case REFRESH:
                r.set(0.16f, 0.16f, 0.84f, 0.84f);
                p.addArc(r, -60f, 280f);
                p.moveTo(0.70f, 0.10f);
                p.lineTo(0.88f, 0.26f);
                p.lineTo(0.66f, 0.32f);
                break;
            case SHARE: {
                r.set(0.60f, 0.10f, 0.84f, 0.34f);
                p.addOval(r, Path.Direction.CW);
                r.set(0.60f, 0.66f, 0.84f, 0.90f);
                p.addOval(r, Path.Direction.CW);
                r.set(0.12f, 0.38f, 0.36f, 0.62f);
                p.addOval(r, Path.Direction.CW);
                line(p, 0.34f, 0.44f, 0.62f, 0.26f);
                line(p, 0.34f, 0.56f, 0.62f, 0.74f);
                break;
            }
            case COPY:
                r.set(0.34f, 0.10f, 0.90f, 0.66f);
                p.addRoundRect(r, 0.10f, 0.10f, Path.Direction.CW);
                r.set(0.10f, 0.34f, 0.66f, 0.90f);
                p.addRoundRect(r, 0.10f, 0.10f, Path.Direction.CW);
                break;
            case SEARCH:
                r.set(0.14f, 0.14f, 0.72f, 0.72f);
                p.addOval(r, Path.Direction.CW);
                line(p, 0.68f, 0.68f, 0.88f, 0.88f);
                break;
            case FILTER:
                line(p, 0.12f, 0.26f, 0.88f, 0.26f);
                line(p, 0.24f, 0.50f, 0.76f, 0.50f);
                line(p, 0.38f, 0.74f, 0.62f, 0.74f);
                break;
            case TRASH:
                line(p, 0.14f, 0.26f, 0.86f, 0.26f);
                p.moveTo(0.30f, 0.26f);
                p.lineTo(0.30f, 0.16f);
                p.lineTo(0.70f, 0.16f);
                p.lineTo(0.70f, 0.26f);
                p.moveTo(0.24f, 0.26f);
                p.lineTo(0.30f, 0.88f);
                p.lineTo(0.70f, 0.88f);
                p.lineTo(0.76f, 0.26f);
                line(p, 0.44f, 0.40f, 0.44f, 0.74f);
                line(p, 0.56f, 0.40f, 0.56f, 0.74f);
                break;
            case CHEVRON_DOWN:
                p.moveTo(0.22f, 0.38f); p.lineTo(0.5f, 0.66f); p.lineTo(0.78f, 0.38f);
                break;
            case CHEVRON_UP:
                p.moveTo(0.22f, 0.62f); p.lineTo(0.5f, 0.34f); p.lineTo(0.78f, 0.62f);
                break;
            case CHECK:
                p.moveTo(0.18f, 0.52f); p.lineTo(0.42f, 0.76f); p.lineTo(0.84f, 0.26f);
                break;
            case MOON:
                p.addArc(new RectF(0.10f, 0.12f, 0.90f, 0.92f), 60f, 250f);
                p.addArc(new RectF(0.30f, 0.02f, 1.05f, 0.80f), 150f, 170f);
                break;
            case SUN:
                r.set(0.30f, 0.30f, 0.70f, 0.70f);
                p.addOval(r, Path.Direction.CW);
                for (int i = 0; i < 8; i++) {
                    double ang = i * Math.PI / 4;
                    line(p, (float) (0.5 + Math.cos(ang) * 0.40), (float) (0.5 + Math.sin(ang) * 0.40),
                            (float) (0.5 + Math.cos(ang) * 0.50), (float) (0.5 + Math.sin(ang) * 0.50));
                }
                break;
            case DESKTOP:
                r.set(0.10f, 0.16f, 0.90f, 0.68f);
                p.addRoundRect(r, 0.08f, 0.08f, Path.Direction.CW);
                line(p, 0.5f, 0.68f, 0.5f, 0.84f);
                line(p, 0.30f, 0.86f, 0.70f, 0.86f);
                break;
            case MASK:
                p.moveTo(0.14f, 0.50f);
                p.cubicTo(0.16f, 0.26f, 0.84f, 0.26f, 0.86f, 0.50f);
                r.set(0.16f, 0.44f, 0.46f, 0.70f);
                p.addOval(r, Path.Direction.CW);
                r.set(0.54f, 0.44f, 0.84f, 0.70f);
                p.addOval(r, Path.Direction.CW);
                line(p, 0.44f, 0.56f, 0.56f, 0.56f);
                break;
            case BOLT:
                p.moveTo(0.56f, 0.08f);
                p.lineTo(0.28f, 0.56f);
                p.lineTo(0.48f, 0.56f);
                p.lineTo(0.42f, 0.92f);
                p.lineTo(0.72f, 0.44f);
                p.lineTo(0.52f, 0.44f);
                p.close();
                break;
            case DNS:
                r.set(0.12f, 0.14f, 0.88f, 0.42f);
                p.addRoundRect(r, 0.08f, 0.08f, Path.Direction.CW);
                r.set(0.12f, 0.58f, 0.88f, 0.86f);
                p.addRoundRect(r, 0.08f, 0.08f, Path.Direction.CW);
                line(p, 0.24f, 0.28f, 0.25f, 0.28f);
                line(p, 0.24f, 0.72f, 0.25f, 0.72f);
                line(p, 0.38f, 0.28f, 0.52f, 0.28f);
                line(p, 0.38f, 0.72f, 0.52f, 0.72f);
                break;
            case PROXY:
                line(p, 0.16f, 0.30f, 0.80f, 0.30f);
                p.moveTo(0.66f, 0.18f); p.lineTo(0.82f, 0.30f); p.lineTo(0.66f, 0.42f);
                p.moveTo(0.84f, 0.70f); p.lineTo(0.20f, 0.70f);
                p.moveTo(0.34f, 0.58f); p.lineTo(0.18f, 0.70f); p.lineTo(0.34f, 0.82f);
                break;
            case LOCK:
            case UNLOCK:
                r.set(0.22f, 0.44f, 0.78f, 0.88f);
                p.addRoundRect(r, 0.10f, 0.10f, Path.Direction.CW);
                if (type == LOCK) {
                    p.addArc(new RectF(0.32f, 0.14f, 0.68f, 0.52f), 180f, 180f);
                } else {
                    p.addArc(new RectF(0.44f, 0.10f, 0.86f, 0.48f), 180f, 160f);
                }
                break;
            case BOOK:
                p.moveTo(0.18f, 0.14f);
                p.lineTo(0.62f, 0.14f);
                p.lineTo(0.82f, 0.32f);
                p.lineTo(0.82f, 0.86f);
                p.lineTo(0.18f, 0.86f);
                p.close();
                line(p, 0.62f, 0.14f, 0.62f, 0.34f);
                line(p, 0.62f, 0.34f, 0.82f, 0.34f);
                break;
            case GRID:
                for (int i = 0; i < 2; i++) {
                    for (int j = 0; j < 2; j++) {
                        float l = 0.16f + i * 0.38f, t = 0.16f + j * 0.38f;
                        r.set(l, t, l + 0.30f, t + 0.30f);
                        p.addRoundRect(r, 0.06f, 0.06f, Path.Direction.CW);
                    }
                }
                break;
            case INFO:
                r.set(0.14f, 0.14f, 0.86f, 0.86f);
                p.addOval(r, Path.Direction.CW);
                line(p, 0.5f, 0.44f, 0.5f, 0.70f);
                line(p, 0.5f, 0.30f, 0.5f, 0.31f);
                break;
            case WARNING:
                // 圆角三角形 + 感叹号
                p.moveTo(0.5f, 0.14f);
                p.lineTo(0.92f, 0.86f);
                p.lineTo(0.08f, 0.86f);
                p.close();
                line(p, 0.5f, 0.40f, 0.5f, 0.63f);
                line(p, 0.5f, 0.73f, 0.5f, 0.74f);
                break;
            case STOP:
                r.set(0.22f, 0.22f, 0.78f, 0.78f);
                p.addRoundRect(r, 0.10f, 0.10f, Path.Direction.CW);
                break;
            case FULLSCREEN:
                line(p, 0.14f, 0.36f, 0.14f, 0.14f); line(p, 0.14f, 0.14f, 0.36f, 0.14f);
                line(p, 0.86f, 0.36f, 0.86f, 0.14f); line(p, 0.86f, 0.14f, 0.64f, 0.14f);
                line(p, 0.14f, 0.64f, 0.14f, 0.86f); line(p, 0.14f, 0.86f, 0.36f, 0.86f);
                line(p, 0.86f, 0.64f, 0.86f, 0.86f); line(p, 0.86f, 0.86f, 0.64f, 0.86f);
                break;
            case FONT:
                line(p, 0.22f, 0.84f, 0.5f, 0.16f);
                line(p, 0.78f, 0.84f, 0.5f, 0.16f);
                line(p, 0.34f, 0.60f, 0.66f, 0.60f);
                break;
            case PALETTE:
                r.set(0.12f, 0.12f, 0.88f, 0.88f);
                p.addOval(r, Path.Direction.CW);
                line(p, 0.34f, 0.36f, 0.35f, 0.36f);
                line(p, 0.62f, 0.34f, 0.63f, 0.34f);
                line(p, 0.30f, 0.64f, 0.31f, 0.64f);
                break;
            case LINK:
                line(p, 0.42f, 0.58f, 0.58f, 0.42f);
                r.set(0.10f, 0.44f, 0.44f, 0.72f);
                p.addRoundRect(r, 0.14f, 0.14f, Path.Direction.CW);
                r.set(0.56f, 0.28f, 0.90f, 0.56f);
                p.addRoundRect(r, 0.14f, 0.14f, Path.Direction.CW);
                break;
            case IMAGE:
                r.set(0.12f, 0.18f, 0.88f, 0.82f);
                p.addRoundRect(r, 0.10f, 0.10f, Path.Direction.CW);
                p.moveTo(0.16f, 0.74f); p.lineTo(0.38f, 0.46f); p.lineTo(0.56f, 0.66f);
                p.lineTo(0.66f, 0.54f); p.lineTo(0.84f, 0.78f);
                line(p, 0.62f, 0.34f, 0.63f, 0.34f);
                break;
            case EDIT:
                p.moveTo(0.16f, 0.84f);
                p.lineTo(0.22f, 0.62f);
                p.lineTo(0.66f, 0.18f);
                p.lineTo(0.82f, 0.34f);
                p.lineTo(0.38f, 0.78f);
                p.close();
                line(p, 0.56f, 0.28f, 0.72f, 0.44f);
                break;
            case EXTERNAL:
                line(p, 0.42f, 0.22f, 0.78f, 0.22f);
                line(p, 0.78f, 0.22f, 0.78f, 0.58f);
                line(p, 0.78f, 0.22f, 0.46f, 0.54f);
                p.moveTo(0.72f, 0.60f);
                p.lineTo(0.72f, 0.80f);
                p.lineTo(0.20f, 0.80f);
                p.lineTo(0.20f, 0.28f);
                p.lineTo(0.40f, 0.28f);
                break;
            case SAVE:
                p.moveTo(0.16f, 0.20f); p.lineTo(0.68f, 0.20f); p.lineTo(0.84f, 0.36f);
                p.lineTo(0.84f, 0.80f); p.lineTo(0.16f, 0.80f); p.close();
                line(p, 0.34f, 0.20f, 0.34f, 0.42f); line(p, 0.34f, 0.42f, 0.66f, 0.42f);
                line(p, 0.34f, 0.78f, 0.34f, 0.58f); line(p, 0.66f, 0.58f, 0.66f, 0.78f);
                break;
            case PUZZLE:
                // 拼图块：左侧凸起 + 右侧缺口
                p.moveTo(0.20f, 0.20f);
                p.lineTo(0.42f, 0.20f);
                p.cubicTo(0.42f, 0.08f, 0.58f, 0.08f, 0.58f, 0.20f);
                p.lineTo(0.80f, 0.20f);
                p.lineTo(0.80f, 0.42f);
                p.cubicTo(0.92f, 0.42f, 0.92f, 0.58f, 0.80f, 0.58f);
                p.lineTo(0.80f, 0.80f);
                p.lineTo(0.58f, 0.80f);
                p.cubicTo(0.58f, 0.92f, 0.42f, 0.92f, 0.42f, 0.80f);
                p.lineTo(0.20f, 0.80f);
                p.close();
                break;
            case CODE:
                line(p, 0.36f, 0.26f, 0.14f, 0.50f); line(p, 0.14f, 0.50f, 0.36f, 0.74f);
                line(p, 0.64f, 0.26f, 0.86f, 0.50f); line(p, 0.86f, 0.50f, 0.64f, 0.74f);
                break;
            case TERMINAL:
                r.set(0.12f, 0.18f, 0.88f, 0.82f);
                p.addRoundRect(r, 0.10f, 0.10f, Path.Direction.CW);
                line(p, 0.28f, 0.40f, 0.42f, 0.50f); line(p, 0.42f, 0.50f, 0.28f, 0.60f);
                line(p, 0.52f, 0.60f, 0.70f, 0.60f);
                break;
            case CUBE:
                p.moveTo(0.50f, 0.12f); p.lineTo(0.86f, 0.32f); p.lineTo(0.86f, 0.68f);
                p.lineTo(0.50f, 0.88f); p.lineTo(0.14f, 0.68f); p.lineTo(0.14f, 0.32f);
                p.close();
                line(p, 0.14f, 0.32f, 0.50f, 0.52f); line(p, 0.86f, 0.32f, 0.50f, 0.52f);
                line(p, 0.50f, 0.52f, 0.50f, 0.88f);
                break;
            case KEY:
                r.set(0.10f, 0.34f, 0.44f, 0.66f);
                p.addOval(r, Path.Direction.CW);
                line(p, 0.42f, 0.50f, 0.88f, 0.50f);
                line(p, 0.74f, 0.50f, 0.74f, 0.64f);
                line(p, 0.86f, 0.50f, 0.86f, 0.60f);
                break;
            case CLOUD_OFF:
                // 云朵轮廓 + 斜杠：断网语义
                p.moveTo(0.34f, 0.70f);
                p.cubicTo(0.16f, 0.70f, 0.10f, 0.53f, 0.26f, 0.46f);
                p.cubicTo(0.23f, 0.27f, 0.48f, 0.18f, 0.58f, 0.32f);
                p.cubicTo(0.74f, 0.24f, 0.92f, 0.38f, 0.87f, 0.54f);
                p.cubicTo(0.96f, 0.60f, 0.92f, 0.70f, 0.80f, 0.70f);
                p.lineTo(0.40f, 0.70f);
                line(p, 0.16f, 0.86f, 0.84f, 0.14f);
                break;
            case READ:
                // 一张「正文页」：外框 + 三条左对齐的文本行，末行短一截
                r.set(0.16f, 0.12f, 0.84f, 0.88f);
                p.addRoundRect(r, 0.10f, 0.10f, Path.Direction.CW);
                line(p, 0.30f, 0.30f, 0.70f, 0.30f);
                line(p, 0.30f, 0.50f, 0.70f, 0.50f);
                line(p, 0.30f, 0.70f, 0.55f, 0.70f);
                break;
            default:
                r.set(0.2f, 0.2f, 0.8f, 0.8f);
                p.addOval(r, Path.Direction.CW);
                break;
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(p, paint);
        // 点状图标需要实心点
        if (type == MENU || type == MORE_H || type == INFO || type == PALETTE) {
            paint.setStyle(Paint.Style.FILL);
        }
    }

    /** MENU / MORE_H / INFO / PALETTE 的点需要额外实心绘制。 */
    public static void drawDots(Canvas c, int type, Paint paint, float strokeW) {
        paint.setStyle(Paint.Style.FILL);
        switch (type) {
            case MENU:
                c.drawCircle(0.5f, 0.18f, strokeW * 0.85f, paint);
                c.drawCircle(0.5f, 0.5f, strokeW * 0.85f, paint);
                c.drawCircle(0.5f, 0.82f, strokeW * 0.85f, paint);
                break;
            case MORE_H:
                c.drawCircle(0.18f, 0.5f, strokeW * 0.85f, paint);
                c.drawCircle(0.5f, 0.5f, strokeW * 0.85f, paint);
                c.drawCircle(0.82f, 0.5f, strokeW * 0.85f, paint);
                break;
            case INFO:
                c.drawCircle(0.5f, 0.31f, strokeW * 0.9f, paint);
                break;
            case PALETTE:
                c.drawCircle(0.34f, 0.38f, strokeW * 0.8f, paint);
                c.drawCircle(0.62f, 0.34f, strokeW * 0.8f, paint);
                c.drawCircle(0.40f, 0.64f, strokeW * 0.8f, paint);
                break;
            default:
                break;
        }
        paint.setStyle(Paint.Style.STROKE);
    }
}
