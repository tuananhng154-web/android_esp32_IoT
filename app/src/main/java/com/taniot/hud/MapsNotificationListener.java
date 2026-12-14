package com.taniot.hud;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MapsNotificationListener extends NotificationListenerService {
    private static final String TAG = "TanIoT_MapsListener";
    private static final String GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps";

    private String lastSentCommand = "";
    private long lastSentTime = 0;

    // Pattern tìm khoảng cách (ví dụ: "250 m", "80m", "1,5 km", "1.2km", "500m")
    private final Pattern distancePattern = Pattern.compile("(\\d+(?:[.,]\\d+)?\\s*(?:m|km))", Pattern.CASE_INSENSITIVE);

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) return;

        String packageName = sbn.getPackageName();
        if (!GOOGLE_MAPS_PACKAGE.equals(packageName)) {
            return;
        }

        Notification notification = sbn.getNotification();
        Bundle extras = notification.extras;
        if (extras == null) return;

        // 1. Thu thập thông tin văn bản từ Google Maps
        CharSequence titleChar = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence textChar = extras.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence subTextChar = extras.getCharSequence(Notification.EXTRA_SUB_TEXT);

        String title = titleChar != null ? titleChar.toString() : "";
        String text = textChar != null ? textChar.toString() : "";
        String subText = subTextChar != null ? subTextChar.toString() : "";

        // Thu thập toàn bộ văn bản để không bỏ sót từ khóa nào
        StringBuilder textCollector = new StringBuilder();
        if (notification.tickerText != null) {
            textCollector.append(notification.tickerText).append(" ");
        }
        textCollector.append(title).append(" ").append(text).append(" ").append(subText).append(" ");

        for (String key : extras.keySet()) {
            Object value = extras.get(key);
            if (value instanceof CharSequence) {
                textCollector.append(value.toString()).append(" ");
            } else if (value instanceof CharSequence[]) {
                for (CharSequence cs : (CharSequence[]) value) {
                    if (cs != null) textCollector.append(cs.toString()).append(" ");
                }
            }
        }

        String fullMessage = textCollector.toString().trim();
        Log.d(TAG, "[Google Maps Raw Text]: " + fullMessage);

        // Hiển thị nội dung nhận được lên màn hình app
        BleManager.getInstance().notifyLog("[Maps Text]: " + (title.isEmpty() ? "" : title + " | ") + text);

        // 2. Tạo context của Google Maps để truy cập tài nguyên chính xác
        Context mapsContext = getMapsContext();

        // 3. Phân tích hướng rẽ theo cơ chế 6 tầng tối ưu
        String directionCode = parseDirection(fullMessage, notification, extras, mapsContext);

        // 4. Phân tích khoảng cách rẽ (ưu tiên Title trước)
        String distance = parseDistance(titleChar, textChar, fullMessage);

        // 5. Gửi lệnh chuẩn xuống ESP32
        if (directionCode != null && !distance.isEmpty()) {
            String command = directionCode + "," + distance;

            long now = System.currentTimeMillis();
            if (!command.equals(lastSentCommand) || (now - lastSentTime > 1200)) {
                lastSentCommand = command;
                lastSentTime = now;
                BleManager.getInstance().sendData(command);
                BleManager.getInstance().notifyLog("[HUD <<] " + getDirectionLabel(directionCode) + " " + distance);
            }
        }
    }

    private Context getMapsContext() {
        try {
            return createPackageContext(GOOGLE_MAPS_PACKAGE, Context.CONTEXT_IGNORE_SECURITY);
        } catch (Exception e) {
            Log.w(TAG, "Không thể tạo mapsContext: " + e.getMessage());
            return this;
        }
    }

    private String getDirectionLabel(String code) {
        if ("L".equals(code)) return "RẼ TRÁI ⬅";
        if ("R".equals(code)) return "RẼ PHẢI ➡";
        if ("U".equals(code)) return "QUAY ĐẦU ↩";
        if ("F".equals(code)) return "TỚI ĐÍCH 🏁";
        return "ĐI THẲNG ⬆";
    }

    /**
     * HỆ THỐNG NHẬN DIỆN HƯỚNG RẼ TỐI ƯU:
     * - Tầng 1: Đích đến (Finish)
     * - Tầng 2: Từ điển tiếng Việt mở rộng trong văn bản (Ưu tiên số 1 khi có chữ)
     * - Tầng 3: Bóc tách pixel MŨI TÊN TRẮNG (loại bỏ 100% nền xanh lá, nhận diện Left/Right/UTurn)
     * - Tầng 4: Tên tài nguyên icon gốc (Resource Entry Name)
     * - Tầng 5: Từ khóa Đi thẳng
     * - Tầng 6: Giữ nguyên hướng rẽ trước đó khi đang tiếp cận điểm rẽ
     */
    private String parseDirection(String fullText, Notification notification, Bundle extras, Context mapsContext) {
        String lower = fullText.toLowerCase();

        // ================= TẦNG 1: TỪ KHÓA ĐÍCH ĐẾN =================
        if (lower.contains("đến nơi") || lower.contains("đến đích") || lower.contains("bạn đã đến")
                || lower.contains("điểm đến") || lower.contains("tới đích") || lower.contains("tới nơi")
                || lower.contains("arrived") || lower.contains("destination")) {
            BleManager.getInstance().notifyLog("[Nhận diện]: TỚI ĐÍCH 🏁");
            return "F";
        }

        // ================= TẦNG 2: BỘ TỪ ĐIỂN TIẾNG VIỆT (ƯU TIÊN TUYỆT ĐỐI KHI CÓ CHỮ) =================
        // 1. Quay đầu (U-Turn)
        if (lower.contains("quay đầu") || lower.contains("vòng lại") || lower.contains("vòng ngược lại")
                || lower.contains("u-turn") || lower.contains("uturn")) {
            BleManager.getInstance().notifyLog("[Text Match]: QUAY ĐẦU ↩");
            return "U";
        }

        // 2. Rẽ trái
        boolean textHasLeft = lower.contains("rẽ trái") || lower.contains("quẹo trái") || lower.contains("bên trái")
                || lower.contains("sang trái") || lower.contains("chếch trái") || lower.contains("chếch sang trái")
                || lower.contains("ngoặt trái") || lower.contains("làn trái") || lower.contains("tay trái")
                || lower.contains("ôm cua trái") || lower.contains("về bên trái")
                || lower.contains("turn left") || lower.contains("keep left") || lower.contains("bear left")
                || lower.contains("fork left") || lower.contains("sharp left");

        // 3. Rẽ phải
        boolean textHasRight = lower.contains("rẽ phải") || lower.contains("quẹo phải") || lower.contains("bên phải")
                || lower.contains("sang phải") || lower.contains("chếch phải") || lower.contains("chếch sang phải")
                || lower.contains("ngoặt phải") || lower.contains("làn phải") || lower.contains("tay phải")
                || lower.contains("ôm cua phải") || lower.contains("về bên phải")
                || lower.contains("turn right") || lower.contains("keep right") || lower.contains("bear right")
                || lower.contains("fork right") || lower.contains("sharp right");

        if (textHasLeft && !textHasRight) {
            BleManager.getInstance().notifyLog("[Text Match]: RẼ TRÁI ⬅");
            return "L";
        }
        if (textHasRight && !textHasLeft) {
            BleManager.getInstance().notifyLog("[Text Match]: RẼ PHẢI ➡");
            return "R";
        }

        // ================= TẦNG 3: BÓC TÁCH NÉT VẼ MŨI TÊN TRẮNG TRÊN ICON (LOẠI BỎ NỀN XANH) =================
        Icon largeIcon = notification.getLargeIcon();
        Bitmap largeBitmap = extractIconBitmap(largeIcon, extras.get(Notification.EXTRA_LARGE_ICON), mapsContext);
        if (largeBitmap == null && extras.containsKey("android.largeIcon.big")) {
            Object big = extras.get("android.largeIcon.big");
            if (big instanceof Bitmap) largeBitmap = (Bitmap) big;
        }

        String dirLargePixel = detectDirectionFromBitmap(largeBitmap, "LargeIcon");
        if (dirLargePixel != null && !"S".equals(dirLargePixel)) {
            BleManager.getInstance().notifyLog("[Pixel Match]: " + getDirectionLabel(dirLargePixel));
            return dirLargePixel;
        }

        // ================= TẦNG 4: TÊN TÀI NGUYÊN GỐC CỦA GOOGLE MAPS =================
        String dirFromLargeRes = detectDirectionFromResource(largeIcon, mapsContext, "LargeIcon");
        if (dirFromLargeRes != null && !"S".equals(dirFromLargeRes)) {
            return dirFromLargeRes;
        }
        Icon smallIcon = notification.getSmallIcon();
        String dirFromSmallRes = detectDirectionFromResource(smallIcon, mapsContext, "SmallIcon");
        if (dirFromSmallRes != null && !"S".equals(dirFromSmallRes)) {
            return dirFromSmallRes;
        }

        // Nếu pixel phân tích cho kết quả thẳng rõ ràng
        if ("S".equals(dirLargePixel)) {
            BleManager.getInstance().notifyLog("[Pixel Match]: ĐI THẲNG ⬆");
            return "S";
        }

        // ================= TẦNG 5: TỪ KHÓA ĐI THẲNG TỪ VĂN BẢN =================
        if (lower.contains("đi tiếp") || lower.contains("đi thẳng") || lower.contains("tiếp tục")
                || lower.contains("chạy thẳng") || lower.contains("continue") || lower.contains("straight")
                || lower.contains("head")) {
            BleManager.getInstance().notifyLog("[Text Match]: ĐI THẲNG ⬆");
            return "S";
        }

        // ================= TẦNG 6: GIỮ NGUYÊN HƯỚNG KHI ĐANG TIẾP CẬN ĐIỂM RẼ =================
        if (lastSentCommand.startsWith("L,")) return "L";
        if (lastSentCommand.startsWith("R,")) return "R";
        if (lastSentCommand.startsWith("U,")) return "U";

        return "S";
    }

    /**
     * Nhận diện hướng rẽ trực tiếp từ Tên tài nguyên (Resource Name) của Icon trong Google Maps.
     */
    private String detectDirectionFromResource(Icon icon, Context mapsContext, String sourceTag) {
        if (icon == null || mapsContext == null) return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (icon.getType() == Icon.TYPE_RESOURCE) {
                int resId = icon.getResId();
                if (resId != 0) {
                    try {
                        String resName = mapsContext.getResources().getResourceEntryName(resId).toLowerCase();
                        Log.d(TAG, "[" + sourceTag + " ResName]: " + resName);
                        BleManager.getInstance().notifyLog("[" + sourceTag + " Res]: " + resName);

                        if (resName.contains("uturn") || resName.contains("u_turn") || resName.contains("reverse")) {
                            BleManager.getInstance().notifyLog("[Khớp Res]: QUAY ĐẦU (U-Turn)");
                            return "U";
                        }
                        if (resName.contains("left") || resName.contains("slight_left") || resName.contains("sharp_left")) {
                            BleManager.getInstance().notifyLog("[Khớp Res]: RẼ TRÁI ⬅");
                            return "L";
                        }
                        if (resName.contains("right") || resName.contains("slight_right") || resName.contains("sharp_right")) {
                            BleManager.getInstance().notifyLog("[Khớp Res]: RẼ PHẢI ➡");
                            return "R";
                        }
                        if (resName.contains("straight") || resName.contains("continue")) {
                            return "S";
                        }
                        if (resName.contains("destination") || resName.contains("finish") || resName.contains("flag")) {
                            return "F";
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "Không tìm thấy tên tài nguyên cho icon: " + e.getMessage());
                    }
                }
            }
        }
        return null;
    }

    /**
     * Thuật toán bóc tách mũi tên và phân tích hình học pixel:
     * Nét vẽ mũi tên của Google Maps LUÔN LUÔN là màu TRẮNG tinh (r > 185, g > 185, b > 185, a > 140).
     * Nền của Google Maps là hình tròn màu xanh lá cây đặc (r ≈ 15, g ≈ 157, b ≈ 88) hoặc nền tối.
     * Vì thế, việc chỉ thu thập các pixel TRẮNG sẽ loại bỏ 100% nền xanh lá và nền trong suốt!
     */
    private String detectDirectionFromBitmap(Bitmap bitmap, String sourceName) {
        if (bitmap == null) return null;

        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width < 12 || height < 12) return null;

        long leftPixels = 0;
        long rightPixels = 0;
        long totalWhitePixels = 0;
        long sumX = 0;
        long sumY = 0;
        int midX = width / 2;

        int minX = width, maxX = 0;
        int minY = height, maxY = 0;

        int startX = Math.max(1, width / 20);
        int endX = width - startX;
        int startY = Math.max(1, height / 20);
        int endY = height - startY;

        for (int y = startY; y < endY; y++) {
            for (int x = startX; x < endX; x++) {
                int pixel = bitmap.getPixel(x, y);
                int a = (pixel >>> 24) & 0xff;
                int r = (pixel >>> 16) & 0xff;
                int g = (pixel >>> 8) & 0xff;
                int b = pixel & 0xff;

                // Nét vẽ mũi tên Google Maps là màu trắng sáng nổi bật: R > 185, G > 185, B > 185
                boolean isWhiteArrow = (a > 140 && r > 185 && g > 185 && b > 185);

                if (isWhiteArrow) {
                    totalWhitePixels++;
                    sumX += x;
                    sumY += y;

                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;

                    if (x < midX - (width / 24)) {
                        leftPixels++;
                    } else if (x > midX + (width / 24)) {
                        rightPixels++;
                    }
                }
            }
        }

        // Nếu không tìm thấy đủ pixel trắng
        if (totalWhitePixels < 20) {
            return null;
        }

        double avgX = (double) sumX / (double) totalWhitePixels;
        double avgY = (double) sumY / (double) totalWhitePixels;
        double normAvgX = avgX / (double) width; // 0.0 (rất trái) -> 0.5 (giữa) -> 1.0 (rất phải)
        double normAvgY = avgY / (double) height;

        double lrTotal = leftPixels + rightPixels;
        double leftRatio = lrTotal > 0 ? (double) leftPixels / lrTotal : 0.5;
        double rightRatio = lrTotal > 0 ? (double) rightPixels / lrTotal : 0.5;

        // Nhận diện hình dạng Quay đầu (U-Turn):
        // Mũi tên quay đầu có vòm cung ở nửa trên và 2 chân kéo xuống ở 1/3 dưới đáy
        int bottomThirdY = minY + (maxY - minY) * 2 / 3;
        int bottomPixelsLeft = 0;
        int bottomPixelsRight = 0;
        for (int y = bottomThirdY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                int pixel = bitmap.getPixel(x, y);
                int a = (pixel >>> 24) & 0xff;
                int r = (pixel >>> 16) & 0xff;
                int g = (pixel >>> 8) & 0xff;
                int b = pixel & 0xff;
                if (a > 140 && r > 185 && g > 185 && b > 185) {
                    if (x < midX - (width / 16)) bottomPixelsLeft++;
                    else if (x > midX + (width / 16)) bottomPixelsRight++;
                }
            }
        }

        boolean isUTurnShape = (bottomPixelsLeft > 8 && bottomPixelsRight > 8 && normAvgY > 0.46);

        String debugMsg = String.format("[%s %dx%d] WhitePix=%d | L=%.0f%% | R=%.0f%% | CenterX=%.2f | UTurn=%b",
                sourceName, width, height, totalWhitePixels, leftRatio * 100, rightRatio * 100, normAvgX, isUTurnShape);
        Log.d(TAG, debugMsg);
        BleManager.getInstance().notifyLog(debugMsg);

        // Ưu tiên phát hiện Quay đầu (U-Turn)
        if (isUTurnShape) {
            return "U";
        }

        // 1. RẼ PHẢI (R): Nét vẽ dồn sang bên phải (> 56%) HOẶC trọng tâm lệch phải (> 0.53)
        if (rightRatio > 0.56 || normAvgX > 0.53) {
            return "R";
        }

        // 2. RẼ TRÁI (L): Nét vẽ dồn sang bên trái (> 56%) HOẶC trọng tâm lệch trái (< 0.47)
        if (leftRatio > 0.56 || normAvgX < 0.47) {
            return "L";
        }

        // 3. ĐI THẲNG (S): Nét vẽ cân đối hai bên
        return "S";
    }

    private Bitmap extractIconBitmap(Icon icon, Object fallback, Context mapsContext) {
        if (icon != null) {
            try {
                Context targetContext = (mapsContext != null) ? mapsContext : this;
                Drawable drawable = icon.loadDrawable(targetContext);
                if (drawable != null) {
                    return drawableToBitmap(drawable);
                }
            } catch (Exception e) {
                Log.w(TAG, "Lỗi loadDrawable với mapsContext: " + e.getMessage());
                try {
                    Drawable drawable = icon.loadDrawable(this);
                    if (drawable != null) return drawableToBitmap(drawable);
                } catch (Exception ignored) {}
            }
        }
        if (fallback instanceof Bitmap) {
            return (Bitmap) fallback;
        } else if (fallback instanceof Icon) {
            try {
                Context targetContext = (mapsContext != null) ? mapsContext : this;
                Drawable drawable = ((Icon) fallback).loadDrawable(targetContext);
                if (drawable != null) return drawableToBitmap(drawable);
            } catch (Exception ignored) {}
        }
        return null;
    }

    private Bitmap drawableToBitmap(Drawable drawable) {
        if (drawable instanceof BitmapDrawable) {
            BitmapDrawable bitmapDrawable = (BitmapDrawable) drawable;
            if (bitmapDrawable.getBitmap() != null) {
                return bitmapDrawable.getBitmap();
            }
        }
        int w = drawable.getIntrinsicWidth() > 0 ? drawable.getIntrinsicWidth() : 72;
        int h = drawable.getIntrinsicHeight() > 0 ? drawable.getIntrinsicHeight() : 72;
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        drawable.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
        drawable.draw(canvas);
        return bitmap;
    }

    private String parseDistance(CharSequence title, CharSequence text, String fullMessage) {
        if (title != null) {
            Matcher m = distancePattern.matcher(title);
            if (m.find()) return cleanDistance(m.group(1));
        }
        if (text != null) {
            Matcher m = distancePattern.matcher(text);
            if (m.find()) return cleanDistance(m.group(1));
        }
        Matcher m = distancePattern.matcher(fullMessage);
        if (m.find()) return cleanDistance(m.group(1));
        return "100m";
    }

    private String cleanDistance(String d) {
        if (d == null) return "100m";
        return d.replaceAll("\\s+", "").replace(',', '.');
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn != null && GOOGLE_MAPS_PACKAGE.equals(sbn.getPackageName())) {
            lastSentCommand = "";
            BleManager.getInstance().sendData("F,0m");
            BleManager.getInstance().notifyLog("[Maps] Kết thúc chuyến đi");
        }
    }
}
