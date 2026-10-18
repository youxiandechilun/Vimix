package com.vimix.account.service;

import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.model.AuthModels.Channel;
import com.vimix.account.model.AuthModels.ChannelRow;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.time.Clock;
import org.springframework.stereotype.Service;

/**
 * 邮件／短信投递：本机开发信箱（仅 local）、通用 SMTP 邮件、通用 HTTP 短信模板。
 * 服务商受理不等于送达；开发信箱不冒充真实送达。
 */
@Service
public class MessageChannelService {

    private final VerificationMapper mapper;
    private final VimixProperties properties;
    private final MessageSenders senders;
    private final Clock clock;

    public MessageChannelService(VerificationMapper mapper, VimixProperties properties, MessageSenders senders, Clock clock) {
        this.mapper = mapper;
        this.properties = properties;
        this.senders = senders;
        this.clock = clock;
    }

    public ChannelRow require(Channel channel) {
        ChannelRow row = mapper.channel(channel.name());
        if (row == null || !row.usable() || (row.isDevMailbox() && !properties.isLocal())) {
            throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE,
                    channel == Channel.EMAIL ? "邮件通道未配置或不可用" : "短信通道未配置或不可用");
        }
        return row;
    }

    public boolean available(Channel channel) {
        ChannelRow row = mapper.channel(channel.name());
        return row != null && row.usable() && (!row.isDevMailbox() || properties.isLocal());
    }

    /** 返回投递方式说明；开发信箱返回 DEV_MAILBOX，客户端据此标注“开发通道”。code 供短信模板单独引用。 */
    public String deliver(Channel channel, String target, String content, String code) {
        return send(require(channel), target, content, code);
    }

    /** 后台通道测试：按当前配置向指定目标发送一条测试消息（不要求通道已验证）。 */
    public String sendTest(ChannelRow row, String target) {
        return send(row, target, "【Vimix】通道测试消息，收到即表示配置可用。", "000000");
    }

    private String send(ChannelRow row, String target, String content, String code) {
        switch (row.provider()) {
            case "DEV_MAILBOX" -> {
                if (!properties.isLocal()) {
                    throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "开发信箱仅限本机环境");
                }
                mapper.insertDevMail(row.channel(), target, content, clock.instant());
                return "DEV_MAILBOX";
            }
            case "SMTP" -> {
                senders.sendMail(row, target, "【Vimix】" + (content.contains("验证码") ? "验证码" : "通知"), content);
                return "SMTP";
            }
            case "HTTP_SMS" -> {
                senders.sendSms(row, target, code, content);
                return "HTTP_SMS";
            }
            default -> throw new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE, "该通道供应商尚未适配");
        }
    }
}
