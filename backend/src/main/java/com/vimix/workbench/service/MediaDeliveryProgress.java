package com.vimix.workbench.service;

import java.util.Set;

/** 供应商已交付结果地址与本机取得文件是两个独立阶段。只使用受控代码发布进度。 */
final class MediaDeliveryProgress {
    private MediaDeliveryProgress() { }

    static boolean downloading(String code) {
        return "RESULT_DOWNLOAD_PENDING".equals(code) || "RESULT_DOWNLOAD_FAILED".equals(code);
    }

    static String progress(String type, String status, String code) {
        if (!downloading(code) || Set.of("SUCCEEDED", "CANCELLED", "CANCEL_REQUESTED").contains(status)) return null;
        String media = media(type);
        return Set.of("FAILED", "PARTIAL").contains(status)
                ? "上游已完成，" + media + "文件尚未取回"
                : "上游已完成，正在取回" + media + "文件";
    }

    static String message(String type, String status, String code) {
        if (!downloading(code)) return null;
        return Set.of("FAILED", "PARTIAL").contains(status)
                ? "上游已完成，但" + media(type) + "文件未能取回，请核实原任务结果；不会自动重新生成"
                : "上游已完成，但" + media(type) + "文件尚未成功下载，正在按原任务重试取回，请勿重复生成";
    }

    private static String media(String type) {
        return "IMAGE".equals(type) ? "图片" : "SPEECH".equals(type) ? "音频" : "视频";
    }
}
