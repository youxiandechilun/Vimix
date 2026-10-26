package com.vimix.workbench.service.media;

/** 视频工作区的两种确认画幅；旧任务未记录画幅时沿用竖屏。 */
public record VideoFrameSize(int width,int height) {
    public static VideoFrameSize of(String aspectRatio) {
        if (aspectRatio==null || aspectRatio.isBlank() || "9:16".equals(aspectRatio)) return new VideoFrameSize(720,1280);
        if ("16:9".equals(aspectRatio)) return new VideoFrameSize(1280,720);
        throw new IllegalArgumentException("视频画幅仅支持 9:16 或 16:9");
    }

    public String fit() {
        return "scale="+width+":"+height+":force_original_aspect_ratio=decrease,pad="+width+":"+height+":(ow-iw)/2:(oh-ih)/2,setsar=1";
    }

    public boolean landscape() { return width>height; }
}
