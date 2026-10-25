package com.vimix.workbench.service.media;

/** 当前实际适配已验证的参考图数量；报价和执行使用同一限制，超限必须明确拒绝。 */
public final class MediaReferencePolicy {
    private MediaReferencePolicy() {}
    public static int imageInputs(String protocol) {
        return switch (protocol) {
            case "openai-image" -> 4;
            case "ark-image" -> 1;
            default -> 4;
        };
    }
    public static int videoReferences(String protocol) {
        return "openai-video".equals(protocol) ? 7 : 0;
    }

    public static void validateImage(MediaAdapter.Input input) {
        long additional = input.referenceImages().stream().filter(path -> !path.equals(input.inputImage())).distinct().count();
        if (additional > 0 && input.inputImage() == null) {
            throw new MediaAdapter.RejectedException("INPUT_INVALID", "参考图需要同时指定主图，不能忽略参考图生成");
        }
        int maximum = imageInputs(input.model().protocol());
        if ((input.inputImage() == null ? 0 : 1) + additional > maximum) {
            throw new MediaAdapter.RejectedException("CAPABILITY_UNSUPPORTED", "所选图片协议最多支持 " + maximum + " 张输入图，请减少参考图片或更换模型");
        }
    }

    public static void validateVideo(MediaAdapter.Input input) {
        long references = input.referenceImages().stream().filter(path -> !path.equals(input.inputImage())).distinct().count();
        int maximum = videoReferences(input.model().protocol());
        if (references > maximum) throw new MediaAdapter.RejectedException("CAPABILITY_UNSUPPORTED",
                "所选视频协议支持额外参考图数量为 " + maximum + "，请检查输入或更换模型");
    }
}
