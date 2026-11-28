package cn.modificator.launcher.widgets;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

import cn.modificator.launcher.R;
import cn.modificator.launcher.model.AppDataCenter;
import cn.modificator.launcher.model.IconCache;
import cn.modificator.launcher.model.WifiControl;

/**
 * 负责将应用数据绑定到 {@link LauncherAdapter.ItemViewHolder}，
 * 以及处理点击/长按/卸载/隐藏等交互事件。
 * <p>
 * 与 {@link LauncherAdapter} 协作：Adapter 管理 ViewHolder 池和数据列表，
 * Binder 处理"怎样把数据画到 View 上"以及"用户点了之后做什么"。
 */
public class AppItemBinder {

  // =========================================================================
  // 回调接口
  // =========================================================================

  /** 宿主实现此接口以响应用户交互。 */
  public interface Callback {
    /** 普通模式下点击应用 */
    void onItemClick(ResolveInfo info);

    /** 长按应用 */
    void onItemLongClick(View anchor, ResolveInfo info);

    /** 管理模式下点击卸载 */
    void onItemDeleteClick(ResolveInfo info);

    /** 管理模式下切换隐藏状态 */
    void onItemHideToggle(String packageName, boolean hidden);
  }

  // =========================================================================
  // 字段
  // =========================================================================

  private final PackageManager packageManager;
  private final Set<String> hideAppPkg = new HashSet<>();
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private final ExecutorService iconLoadExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
    @Override
    public Thread newThread(Runnable r) {
      Thread thread = new Thread(r, "app-icon-loader");
      thread.setPriority(Thread.NORM_PRIORITY - 2);
      return thread;
    }
  });
  private final Set<String> loadingIcons = Collections.synchronizedSet(new HashSet<String>());
  private final AtomicInteger bindGeneration = new AtomicInteger();

  private Callback callback;
  private IconCache iconCache;
  private boolean isDelete = false;

  // 当前绑定的数据（由 Adapter 在 bindAll 时传入）
  private List<ResolveInfo> dataRef;

  // =========================================================================
  // 构造器
  // =========================================================================

  public AppItemBinder(PackageManager pm) {
    this.packageManager = pm;
  }

  // =========================================================================
  // 外部依赖
  // =========================================================================

  public void setCallback(Callback callback) {
    this.callback = callback;
  }

  public void setIconCache(IconCache iconCache) {
    this.iconCache = iconCache;
  }

  // =========================================================================
  // 管理模式
  // =========================================================================

  public void setDelete(boolean delete) {
    this.isDelete = delete;
  }

  public boolean isDelete() {
    return isDelete;
  }

  // =========================================================================
  // 隐藏应用
  // =========================================================================

  public void setHideAppPkg(Set<String> pkgs) {
    hideAppPkg.clear();
    hideAppPkg.addAll(pkgs);
  }

  public Set<String> getHideAppPkg() {
    return hideAppPkg;
  }

  // =========================================================================
  // 绑定入口（包级可见，由 LauncherAdapter 调用）
  // =========================================================================

  /**
   * 绑定所有 ViewHolder。
   *
   * @param holders ViewHolder 列表
   * @param data    当前页要显示的应用列表
   */
  void bindAll(List<LauncherAdapter.ItemViewHolder> holders, List<ResolveInfo> data) {
    this.dataRef = data;
    final int generation = bindGeneration.incrementAndGet();
    Map<String, File> customIcons = iconCache != null ? iconCache.getCustomIconMap() : null;
    WifiControl.bind(null, customIcons);

    for (int i = 0; i < holders.size(); i++) {
      LauncherAdapter.ItemViewHolder holder = holders.get(i);
      if (i < data.size()) {
        bindItem(holder, i, customIcons, generation);
      } else {
        clearItem(holder);
      }
    }
  }

  /**
   * 更新所有 ViewHolder 的管理模式状态（删除/隐藏按钮可见性）。
   */
  void updateDeleteState(List<LauncherAdapter.ItemViewHolder> holders, List<ResolveInfo> data) {
    for (int i = 0; i < holders.size() && i < data.size(); i++) {
      LauncherAdapter.ItemViewHolder holder = holders.get(i);

      if (!isDelete) {
        holder.menuContainer.setVisibility(View.GONE);
        continue;
      }

      holder.menuContainer.setVisibility(View.VISIBLE);
      String pkg = data.get(i).activityInfo.packageName;

      boolean canDelete = false;
      if (!AppDataCenter.WIFI_PACKAGE_NAME.equals(pkg)
          && !AppDataCenter.LOCK_PACKAGE_NAME.equals(pkg)
          && !AppDataCenter.CLEAR_PACKAGE_NAME.equals(pkg)) {
        try {
          canDelete = (packageManager.getPackageInfo(pkg, 0).applicationInfo.flags
              & ApplicationInfo.FLAG_SYSTEM) == 0;
        } catch (PackageManager.NameNotFoundException ignored) {
        }
      }

      holder.menuDelete.setVisibility(canDelete ? View.VISIBLE : View.GONE);
      holder.menuHide.setSelected(hideAppPkg.contains(pkg));
    }
  }

  // =========================================================================
  // 单项绑定
  // =========================================================================

  private void bindItem(LauncherAdapter.ItemViewHolder holder, int position,
                         Map<String, File> customIcons, int generation) {
    ResolveInfo info = dataRef.get(position);
    String pkg = info.activityInfo.packageName;

    // —— 图标 & 标签 ——
    if (AppDataCenter.WIFI_PACKAGE_NAME.equals(pkg)) {
      WifiControl.bind(holder.itemView, customIcons);
    } else if (AppDataCenter.LOCK_PACKAGE_NAME.equals(pkg)) {
      loadIcon(holder.appImage, pkg, R.drawable.ic_onekeylock, customIcons);
      holder.appName.setText(R.string.item_lockscreen);
    } else if (AppDataCenter.CLEAR_PACKAGE_NAME.equals(pkg)) {
      loadIcon(holder.appImage, pkg, R.drawable.ic_onekeyclear, customIcons);
      holder.appName.setText(R.string.item_clear);
    } else {
      loadIconAsync(holder.appImage, componentKey(info), info, customIcons, generation);
      holder.appName.setText(iconCache != null
          ? iconCache.getLabel(pkg, info, packageManager)
          : info.loadLabel(packageManager));
    }

    // —— 监听器（通过 tag 传递 position，复用单例监听器） ——
    holder.itemView.setTag(position);
    holder.itemView.setOnClickListener(clickListener);
    holder.itemView.setOnLongClickListener(longClickListener);
    holder.menuDelete.setTag(position);
    holder.menuDelete.setOnClickListener(deleteClickListener);
    holder.menuHide.setTag(position);
    holder.menuHide.setOnClickListener(hideClickListener);

    holder.itemView.setVisibility(View.VISIBLE);
    holder.itemView.setAlpha(1);
  }

  private void clearItem(LauncherAdapter.ItemViewHolder holder) {
    holder.appName.setText("");
    holder.appImage.setImageDrawable(null);
    holder.itemView.setOnClickListener(null);
    holder.itemView.setOnLongClickListener(null);
    holder.menuDelete.setOnClickListener(null);
    holder.menuHide.setOnClickListener(null);
    holder.itemView.setAlpha(0);
  }

  // =========================================================================
  // 图标加载
  // =========================================================================

  private void loadIcon(ImageView iv, String pkg, int defaultRes,
                         Map<String, File> customIcons) {
    File custom = customIcons != null ? customIcons.get(pkg) : null;
    if (custom != null) {
      setCustomIcon(iv, custom, pkg);
    } else {
      iv.setImageResource(defaultRes);
    }
  }

  private void loadIcon(ImageView iv, String pkg, ResolveInfo info,
                          Map<String, File> customIcons) {
    File custom = customIcons != null ? customIcons.get(pkg) : null;
    if (custom != null) {
      setCustomIcon(iv, custom, componentKey(info));
    } else {
      Drawable icon = iconCache != null
          ? iconCache.getIcon(componentKey(info), info, packageManager)
          : info.loadIcon(packageManager);
      iv.setImageDrawable(icon);
    }
  }

  private void loadIconAsync(final ImageView iv, final String cacheKey, final ResolveInfo info,
                             Map<String, File> customIcons, final int generation) {
    final String pkg = info.activityInfo.packageName;
    File custom = customIcons != null ? customIcons.get(pkg) : null;
    if (custom != null) {
      iv.setTag(R.id.appImage, cacheKey);
      setCustomIcon(iv, custom, cacheKey);
      return;
    }

    iv.setTag(R.id.appImage, cacheKey);
    final int outlineSize = resolveOutlineSize(iv);
    Drawable cached = iconCache != null ? iconCache.getCachedIcon(cacheKey, outlineSize) : null;
    if (cached != null) {
      iv.setImageDrawable(cached);
      return;
    }
    iv.setImageDrawable(null);
    if (!loadingIcons.add(cacheKey)) return;
    iconLoadExecutor.execute(new Runnable() {
      @Override
      public void run() {
        try {
          final Drawable icon = iconCache != null
              ? iconCache.getIcon(cacheKey, info, packageManager, outlineSize)
              : info.loadIcon(packageManager);
          mainHandler.post(new Runnable() {
            @Override
            public void run() {
              Object boundPackage = iv.getTag(R.id.appImage);
              // A result remains valid across a newer bind when the same
              // component is still attached to this cell.
              if (cacheKey.equals(boundPackage) && generation <= bindGeneration.get()) {
                iv.setImageDrawable(icon);
              }
            }
          });
        } finally {
          loadingIcons.remove(cacheKey);
        }
      }
    });
  }

  /** 描边图标的渲染边长；关闭描边时返回 0，表示沿用原始缓存键 */
  private int resolveOutlineSize(ImageView view) {
    if (iconCache == null || !iconCache.isOutlineEnabled()) return 0;
    int size = Math.max(view.getWidth(), view.getHeight());
    if (size <= 0) {
      // 首次绑定时视图尚未测量，先按图标标准尺寸估算
      size = Math.round(48 * view.getResources().getDisplayMetrics().density);
    }
    return Math.max(64, size);
  }

  private String componentKey(ResolveInfo info) {
    if (info == null || info.activityInfo == null) return "";
    return info.activityInfo.packageName + "/" + info.activityInfo.name;
  }

  private void setCustomIcon(ImageView view, File file, String componentKey) {
    BitmapFactory.Options bounds = new BitmapFactory.Options();
    bounds.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
    int target = Math.max(64, Math.max(view.getWidth(), view.getHeight()));
    if (target <= 64) target = 256;
    String customCacheKey = componentKey + "#custom#" + file.lastModified() + "#" + target;
    Drawable cached = iconCache != null ? iconCache.getCachedIcon(customCacheKey) : null;
    if (cached != null) {
      view.setImageDrawable(cached);
      return;
    }
    int sample = 1;
    while (bounds.outWidth / sample > target * 2 || bounds.outHeight / sample > target * 2) {
      sample <<= 1;
    }
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inSampleSize = sample;
    options.inPreferredConfig = Bitmap.Config.ARGB_8888;
    Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
    if (bitmap != null) {
      Drawable drawable = new BitmapDrawable(view.getResources(), bitmap);
      if (iconCache != null) iconCache.putIcon(customCacheKey, drawable);
      view.setImageDrawable(drawable);
    } else {
      view.setImageURI(Uri.fromFile(file));
    }
  }

  public void shutdown() {
    bindGeneration.incrementAndGet();
    loadingIcons.clear();
    mainHandler.removeCallbacksAndMessages(null);
    iconLoadExecutor.shutdownNow();
  }

  // =========================================================================
  // 点击监听器（单例 + tag 传递位置）
  // =========================================================================

  private final View.OnClickListener clickListener = new View.OnClickListener() {
    @Override
    public void onClick(View v) {
      if (callback == null || dataRef == null) return;
      int pos = (int) v.getTag();
      if (pos >= dataRef.size()) return;
      if (isDelete) {
        callback.onItemDeleteClick(dataRef.get(pos));
      } else {
        callback.onItemClick(dataRef.get(pos));
      }
    }
  };

  private final View.OnLongClickListener longClickListener = new View.OnLongClickListener() {
    @Override
    public boolean onLongClick(View v) {
      if (callback == null || dataRef == null) return false;
      int pos = (int) v.getTag();
      if (pos >= dataRef.size()) return false;
      callback.onItemLongClick(v, dataRef.get(pos));
      return true;
    }
  };

  private final View.OnClickListener deleteClickListener = new View.OnClickListener() {
    @Override
    public void onClick(View v) {
      if (callback == null || dataRef == null) return;
      int pos = (int) v.getTag();
      if (pos >= dataRef.size()) return;
      callback.onItemDeleteClick(dataRef.get(pos));
    }
  };

  private final View.OnClickListener hideClickListener = new View.OnClickListener() {
    @Override
    public void onClick(View v) {
      if (dataRef == null) return;
      int pos = (int) v.getTag();
      if (pos >= dataRef.size()) return;
      String pkg = dataRef.get(pos).activityInfo.packageName;
      boolean hidden;
      if (hideAppPkg.contains(pkg)) {
        hideAppPkg.remove(pkg);
        hidden = false;
      } else {
        hideAppPkg.add(pkg);
        hidden = true;
      }
      v.setSelected(hidden);
      if (callback != null) {
        callback.onItemHideToggle(pkg, hidden);
      }
    }
  };
}
