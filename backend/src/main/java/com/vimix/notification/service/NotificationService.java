package com.vimix.notification.service;

import com.vimix.notification.mapper.NotificationMapper;
import com.vimix.notification.mapper.NotificationMapper.NotificationRow;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 站内提醒：按 用户＋对象＋期限版本＋事件＋提前档位 去重。提醒不触发购买、恢复、续期或扣积分。
 * 外部邮件／短信提醒需已验证绑定且用户主动启用，当前未接入真实通道时只发站内。
 */
@Service
public class NotificationService {

    private final NotificationMapper mapper;
    private final Clock clock;

    public NotificationService(NotificationMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
    }

    public void notify(long userId, String eventType, String objectType, long objectId, String versionKey,
            String title, String body) {
        String dedup = userId + ":" + objectType + ":" + objectId + ":" + versionKey + ":" + eventType;
        mapper.insert(userId, eventType, objectType, objectId, dedup.length() > 160 ? dedup.substring(0, 160) : dedup,
                title, body, clock.instant());
    }

    public List<NotificationRow> recent(long userId) {
        return mapper.recent(userId, 50);
    }

    public int unread(long userId) {
        return mapper.unread(userId);
    }

    public void markAllRead(long userId) {
        mapper.markAllRead(userId, clock.instant());
    }
}
