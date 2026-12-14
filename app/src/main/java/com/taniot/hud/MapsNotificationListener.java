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
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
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

        // ================= TẦNG 3: TÊN TÀI NGUYÊN GỐC CỦA GOOGLE MAPS (CHÍNH XÁC TUYỆT ĐỐI NẾU CÓ) =================
        Icon largeIcon = notification.getLargeIcon();
        String dirFromLargeRes = detectDirectionFromResource(largeIcon, mapsContext, "LargeIcon");
        if (dirFromLargeRes != null) {
            return dirFromLargeRes;
        }
        Icon smallIcon = notification.getSmallIcon();
        String dirFromSmallRes = detectDirectionFromResource(smallIcon, mapsContext, "SmallIcon");
        if (dirFromSmallRes != null && !"S".equals(dirFromSmallRes)) {
            return dirFromSmallRes;
        }

        // ================= TẦNG 4: PHÂN TÍCH HÌNH HỌC ĐẦU-CHÂN MŨI TÊN TRÊN BITMAP =================
        Bitmap largeBitmap = extractIconBitmap(largeIcon, extras.get(Notification.EXTRA_LARGE_ICON), mapsContext);
        if (largeBitmap == null && extras.containsKey("android.largeIcon.big")) {
            Object big = extras.get("android.largeIcon.big");
            if (big instanceof Bitmap) largeBitmap = (Bitmap) big;
        }

        String dirLargePixel = detectDirectionFromBitmap(largeBitmap, "LargeIcon");
        if (dirLargePixel != null) {
            BleManager.getInstance().notifyLog("[Pixel Match]: " + getDirectionLabel(dirLargePixel));
            return dirLargePixel;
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
     * Thuật toán phân tích hình học ĐẦU MŨI TÊN so với CHÂN MŨI TÊN (bất biến theo vị trí/lề):
     * - Rẽ PHẢI (R): Chân mũi tên (20-30% dưới) nằm bên TRÁI, đầu mũi tên (50% trên) hướng sang PHẢI => shift > 0.
     * - Rẽ TRÁI (L): Chân mũi tên (20-30% dưới) nằm bên PHẢI, đầu mũi tên (50% trên) hướng sang TRÁI => shift < 0.
     * - Đi THẲNG (S): Chân và đầu cùng nằm chính giữa => shift ≈ 0.
     * - Quay ĐẦU (U): Có vòm rộng ở 30% trên và 2 chân tách biệt (có khoảng trống ở giữa) ở vùng 55%-85% dưới.
     */
    private String detectDirectionFromBitmap(Bitmap bitmap, String sourceName) {
        if (bitmap == null) return null;

        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width < 12 || height < 12) return null;

        int startX = Math.max(1, width / 20);
        int endX = width - startX;
        int startY = Math.max(1, height / 20);
        int endY = height - startY;

        // Xác định chế độ lọc pixel: mặc định lọc nét mũi tên TRẮNG (loại bỏ 100% nền xanh lá & nhánh mờ)
        // Nếu không đủ pixel trắng nhưng nền trong suốt (góc ảnh alpha thấp), fallback sang lọc pixel đục.
        boolean useOpaqueFallback = false;
        int whiteCount = 0;
        for (int y = startY; y < endY; y++) {
            for (int x = startX; x < endX; x++) {
                int pixel = bitmap.getPixel(x, y);
                int a = (pixel >>> 24) & 0xff;
                int r = (pixel >>> 16) & 0xff;
                int g = (pixel >>> 8) & 0xff;
                int b = pixel & 0xff;
                if (a > 160 && r > 185 && g > 185 && b > 185) {
                    whiteCount++;
                }
            }
        }

        if (whiteCount < 20) {
            int c1 = (bitmap.getPixel(0, 0) >>> 24) & 0xff;
            int c2 = (bitmap.getPixel(width - 1, 0) >>> 24) & 0xff;
            int c3 = (bitmap.getPixel(0, height - 1) >>> 24) & 0xff;
            int c4 = (bitmap.getPixel(width - 1, height - 1) >>> 24) & 0xff;
            if (c1 < 50 && c2 < 50 && c3 < 50 && c4 < 50) {
                useOpaqueFallback = true;
            } else {
                return null;
            }
        }

        // Bước 1: Tìm khung bao (bounding box) của riêng nét mũi tên
        int minX = width, maxX = -1;
        int minY = height, maxY = -1;
        long totalPixels = 0;
        long allSumX = 0;

        for (int y = startY; y < endY; y++) {
            for (int x = startX; x < endX; x++) {
                if (isArrowPixel(bitmap.getPixel(x, y), useOpaqueFallback)) {
                    totalPixels++;
                    allSumX += x;
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }

        if (totalPixels < 20 || maxX <= minX || maxY <= minY) {
            return null;
        }

        int boxW = maxX - minX + 1;
        int boxH = maxY - minY + 1;
        if (boxW < 4 || boxH < 4) return null;

        double boxMidX = (minX + maxX) / 2.0;

        // Bước 2: Phân tích vị trí ĐẦU mũi tên (50% trên), CHÂN mũi tên (20-30% dưới) và hình dạng U-Turn theo từng dòng quét ngang
        long topSumX = 0, topCount = 0;
        long botSumX = 0, botCount = 0;
        long vbotSumX = 0, vbotCount = 0;

        int topArchMinX = maxX + 1, topArchMaxX = minX - 1;
        int upperLegTotalRows = 0, upperTwoLegRows = 0;
        int lowerTotalRows = 0, lowerMultiRunRows = 0;

        double topHalfLimit = minY + boxH * 0.50;
        double topArchLimit = minY + boxH * 0.16;
        double botStart = minY + boxH * 0.70;
        double vbotStart = minY + boxH * 0.80;
        double minGap = Math.max(2.0, boxW * 0.16);

        for (int y = minY; y <= maxY; y++) {
            double ny = (y - minY) / (double) boxH;
            int runs = 0;
            boolean inRun = false;
            int firstRunEnd = -1;
            int secondRunStart = -1;

            for (int x = minX; x <= maxX; x++) {
                boolean on = isArrowPixel(bitmap.getPixel(x, y), useOpaqueFallback);
                if (on) {
                    if (y <= topHalfLimit) {
                        topSumX += x;
                        topCount++;
                    }
                    if (y <= topArchLimit) {
                        if (x < topArchMinX) topArchMinX = x;
                        if (x > topArchMaxX) topArchMaxX = x;
                    }
                    if (y >= botStart) {
                        botSumX += x;
                        botCount++;
                    }
                    if (y >= vbotStart) {
                        vbotSumX += x;
                        vbotCount++;
                    }
                    if (!inRun) {
                        runs++;
                        inRun = true;
                        if (runs == 2) secondRunStart = x;
                    }
                } else if (inRun) {
                    inRun = false;
                    if (runs == 1) firstRunEnd = x - 1;
                }
            }

            // Vùng dưới vòm chữ U (18%..44% chiều cao): U-Turn có đúng 2 nhánh dọc tách nhau bởi khoảng trống
            if (ny >= 0.18 && ny <= 0.44) {
                upperLegTotalRows++;
                if (runs == 2 && (secondRunStart - firstRunEnd) >= minGap) {
                    upperTwoLegRows++;
                }
            }
            // Vùng dưới (65%..82% chiều cao): U-Turn vẫn còn đầu mũi tên hướng xuống + chân dọc tách biệt
            if (ny >= 0.65 && ny <= 0.82) {
                lowerTotalRows++;
                if (runs >= 2 && (secondRunStart - firstRunEnd) >= minGap) {
                    lowerMultiRunRows++;
                }
            }
        }

        double botAvgX = (vbotCount >= 5)
                ? (double) vbotSumX / vbotCount
                : (botCount > 0 ? (double) botSumX / botCount : boxMidX);
        double topAvgX = (topCount > 0) ? (double) topSumX / topCount : boxMidX;
        double allAvgX = (double) allSumX / totalPixels;

        // Chuẩn hóa tọa độ theo khung bao mũi tên [0.0 (trái nhất) .. 0.5 (giữa) .. 1.0 (phải nhất)]
        double stemNormX = (botAvgX - minX) / (double) boxW;
        double topNormX = (topAvgX - minX) / (double) boxW;
        double allNormX = (allAvgX - minX) / (double) boxW;

        // Độ lệch của ĐẦU mũi tên so với CHÂN mũi tên:
        // Dương (+): đầu hướng sang PHẢI so với chân -> RẼ PHẢI
        // Âm (-): đầu hướng sang TRÁI so với chân -> RẼ TRÁI
        double shift = topNormX - stemNormX;
        double allShift = allNormX - stemNormX;

        double topArchSpan = (topArchMaxX >= topArchMinX)
                ? (double) (topArchMaxX - topArchMinX + 1) / (double) boxW
                : 0.0;
        double upperTwoLegRatio = upperLegTotalRows > 0 ? (double) upperTwoLegRows / upperLegTotalRows : 0.0;
        double lowerMultiRunRatio = lowerTotalRows > 0 ? (double) lowerMultiRunRows / lowerTotalRows : 0.0;

        boolean isUTurnShape = (topArchSpan >= 0.40 && upperTwoLegRatio >= 0.55 && lowerMultiRunRatio >= 0.25);

        String debugMsg = String.format(
                "[%s %dx%d] Pix=%d | StemX=%.2f | TopX=%.2f | Shift=%+.2f | Arch=%.2f Up2=%.2f Low2=%.2f | UTurn=%b",
                sourceName, width, height, totalPixels, stemNormX, topNormX, shift,
                topArchSpan, upperTwoLegRatio, lowerMultiRunRatio, isUTurnShape);
        Log.d(TAG, debugMsg);
        BleManager.getInstance().notifyLog(debugMsg);

        // 1. QUAY ĐẦU (U-Turn)
        if (isUTurnShape) {
            return "U";
        }

        // 2. RẼ PHẢI (R): đầu mũi tên lệch sang PHẢI so với chân (bao gồm rẽ thường, chếch phải, ngoặt gắt phải)
        if (shift > 0.14 || (allShift > 0.12 && stemNormX < 0.42)) {
            return "R";
        }

        // 3. RẼ TRÁI (L): đầu mũi tên lệch sang TRÁI so với chân (bao gồm rẽ thường, chếch trái, ngoặt gắt trái)
        if (shift < -0.14 || (allShift < -0.12 && stemNormX > 0.58)) {
            return "L";
        }

        // 4. ĐI THẲNG (S): chân và đầu cùng nằm thẳng hàng ở giữa
        return "S";
    }

    private boolean isArrowPixel(int pixel, boolean useOpaqueFallback) {
        int a = (pixel >>> 24) & 0xff;
        if (useOpaqueFallback) {
            return a > 160;
        }
        int r = (pixel >>> 16) & 0xff;
        int g = (pixel >>> 8) & 0xff;
        int b = pixel & 0xff;
        return (a > 160 && r > 185 && g > 185 && b > 185);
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
