SET time_zone = '+00:00';

ALTER TABLE mall_group_buy_participant
    ADD KEY idx_mall_gb_part_member (tenant_id, member_id, id);

INSERT INTO mall_notification_template (
    tenant_id, event_type, channel, enabled, title_template, content_template,
    sms_template_code, sign_name, webhook_target, remark
) VALUES
    ('default', 'GROUP_BUY_SUCCESS', 'IN_APP', TRUE,
     '拼团成团通知',
     '您参与的拼团活动【{{activityTitle}}】已成团（团号 {{bizNo}}），商品 {{spuTitle}} / {{skuName}} 将尽快安排发货。',
     NULL, NULL, NULL, '拼团成团站内信通知'),
    ('default', 'GROUP_BUY_SUCCESS', 'SMS', FALSE,
     '拼团成团通知',
     '您参与的拼团活动【{{activityTitle}}】已成团，团号 {{bizNo}}，请留意后续发货。',
     'SMS_GROUP_BUY_SUCCESS', 'LedgerMall', NULL, '拼团成团短信通知')
ON DUPLICATE KEY UPDATE id = mall_notification_template.id;
