package cn.modificator.launcher.model;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

/**
 * 把应用图标转换成"描边图标"，输出线条色 + 透明底的位图。
 * <p>
 * 形状由两部分合成：
 * <ul>
 *   <li>外轮廓：图标自身的不透明范围（alpha 通道）的 1 像素内边界</li>
 *   <li>内部线条：不透明范围内相邻像素颜色反差足够大的地方，取较暗的一侧</li>
 * </ul>
 * 内部线条用"颜色反差"而不是全局灰度阈值，这样红/黄、蓝/绿这类亮度接近
 * 但色相不同的色块交界也能出线，不会因为某一块偏亮就被整体当成背景。
 * <p>
 * 只依赖 {@link Bitmap} 像素操作，不引入 OpenCV 之类的原生库。
 */
public final class IconOutliner {

  /** alpha 大于等于该值时视为不透明；抗锯齿边缘按 50% 覆盖率切分 */
  private static final int OPAQUE_ALPHA = 128;

  /** 相邻像素单通道差值达到该值才判定为色块交界；调小则线更多、也更容易受渐变干扰 */
  private static final int EDGE_CONTRAST = 40;

  private IconOutliner() {
  }

  /**
   * 渲染描边图标。
   *
   * @param drawable  源图标
   * @param sizePx    输出位图边长（像素）
   * @param lineColor 线条颜色
   * @return 描边位图；源图标为空或全透明时返回 null
   */
  public static Bitmap render(Drawable drawable, int sizePx, int lineColor) {
    if (drawable == null || sizePx <= 0) return null;

    // 不铺白底：需要保留图标自身的 alpha，用它来表示"不透明的范围"
    Bitmap source = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(source);
    drawable.setBounds(0, 0, sizePx, sizePx);
    drawable.draw(canvas);

    final int count = sizePx * sizePx;
    int[] pixels = new int[count];
    source.getPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx);
    source.recycle();

    boolean[] opaque = new boolean[count];
    int opaqueCount = 0;
    for (int i = 0; i < count; i++) {
      if ((pixels[i] >>> 24) >= OPAQUE_ALPHA) {
        opaque[i] = true;
        opaqueCount++;
      }
    }
    if (opaqueCount == 0) return null;

    // 白底合成后的亮度，仅用于判断色块交界两侧哪一边更暗
    byte[] luma = new byte[count];
    for (int i = 0; i < count; i++) {
      if (!opaque[i]) continue;
      int pixel = pixels[i];
      int alpha = pixel >>> 24;
      int r = compositeOnWhite(pixel >> 16 & 0xFF, alpha);
      int g = compositeOnWhite(pixel >> 8 & 0xFF, alpha);
      int b = compositeOnWhite(pixel & 0xFF, alpha);
      luma[i] = (byte) ((r * 77 + g * 151 + b * 28) >> 8);
    }

    int[] outline = new int[count];
    for (int y = 0; y < sizePx; y++) {
      int row = y * sizePx;
      for (int x = 0; x < sizePx; x++) {
        int index = row + x;
        if (!opaque[index]) continue;
        if (isOpaqueEdge(opaque, sizePx, x, y)
            || isColorEdge(pixels, luma, opaque, sizePx, x, y)) {
          outline[index] = lineColor;
        }
      }
    }

    Bitmap result = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
    result.setPixels(outline, 0, sizePx, 0, 0, sizePx, sizePx);
    return result;
  }

  /** 不透明像素的 4 邻域中存在透明像素时即为外轮廓；位图外侧一律视为透明。 */
  private static boolean isOpaqueEdge(boolean[] opaque, int size, int x, int y) {
    if (x == 0 || y == 0 || x == size - 1 || y == size - 1) return true;
    int row = y * size;
    return !opaque[row + x - 1]
        || !opaque[row + x + 1]
        || !opaque[row - size + x]
        || !opaque[row + size + x];
  }

  /** 当前像素是否位于某个色块交界的较暗一侧 */
  private static boolean isColorEdge(
      int[] pixels, byte[] luma, boolean[] opaque, int size, int x, int y) {
    int index = y * size + x;
    int pixel = pixels[index];
    int ownLuma = luma[index] & 0xFF;
    return (x > 0 && isDarkerSide(pixel, ownLuma, pixels, luma, opaque, index - 1))
        || (x < size - 1 && isDarkerSide(pixel, ownLuma, pixels, luma, opaque, index + 1))
        || (y > 0 && isDarkerSide(pixel, ownLuma, pixels, luma, opaque, index - size))
        || (y < size - 1 && isDarkerSide(pixel, ownLuma, pixels, luma, opaque, index + size));
  }

  /**
   * 判断 {@code neighbor} 与当前像素是否构成强反差边界，且当前像素是较暗的一侧。
   * 只取暗侧可以保证边界是 1 像素宽，不会两侧各画一条。
   */
  private static boolean isDarkerSide(
      int pixel, int ownLuma, int[] pixels, byte[] luma, boolean[] opaque, int neighbor) {
    if (!opaque[neighbor]) return false; // 挨着透明区域的情况由外轮廓负责
    if (ownLuma >= (luma[neighbor] & 0xFF)) return false;
    int other = pixels[neighbor];
    int dr = Math.abs((pixel >> 16 & 0xFF) - (other >> 16 & 0xFF));
    int dg = Math.abs((pixel >> 8 & 0xFF) - (other >> 8 & 0xFF));
    int db = Math.abs((pixel & 0xFF) - (other & 0xFF));
    return Math.max(dr, Math.max(dg, db)) >= EDGE_CONTRAST;
  }

  /** 把通道值按 alpha 合成到白底上 */
  private static int compositeOnWhite(int channel, int alpha) {
    return (channel * alpha + 255 * (255 - alpha)) / 255;
  }
}
