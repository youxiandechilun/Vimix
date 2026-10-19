package com.vimix.credit.mapper;

import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.OrderRows.OrderRow;
import com.vimix.credit.model.OrderRows.PackageRow;
import com.vimix.credit.model.OrderRows.PaymentChannelRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface OrderMapper {

    String PACKAGE_COLUMNS = "v.id, v.package_id, p.code, p.name, v.version_no, v.price_minor, v.currency,"
            + " v.credit_micro, v.enabled";
    String ORDER_COLUMNS = "id, order_no, user_id, order_type, sku_version_id, sku_name, amount_minor, currency,"
            + " credit_micro, channel, merchant_id, provider_tx_id, status, return_context, is_dev, expires_at, paid_at,"
            + " credited_at, created_at";

    @Select("SELECT " + PACKAGE_COLUMNS + " FROM credit_package_version v JOIN credit_package p ON p.id = v.package_id"
            + " WHERE v.enabled = 1 AND v.version_no = (SELECT MAX(x.version_no) FROM credit_package_version x"
            + " WHERE x.package_id = v.package_id AND x.enabled = 1) ORDER BY v.credit_micro")
    List<PackageRow> currentPackages();

    @Select("SELECT " + PACKAGE_COLUMNS + " FROM credit_package_version v JOIN credit_package p ON p.id = v.package_id"
            + " ORDER BY p.id, v.version_no DESC")
    List<PackageRow> allPackages();

    @Select("SELECT " + PACKAGE_COLUMNS + " FROM credit_package_version v JOIN credit_package p ON p.id = v.package_id"
            + " WHERE v.id = #{id} FOR SHARE")
    Optional<PackageRow> packageVersion(@Param("id") long id);

    @Select("SELECT channel, provider, status, merchant_id, secret_ciphertext, config_json FROM payment_channel WHERE channel = #{channel}")
    Optional<PaymentChannelRow> channel(@Param("channel") String channel);

    @Select("SELECT channel, provider, status, merchant_id, secret_ciphertext, config_json FROM payment_channel WHERE channel = #{channel} FOR UPDATE")
    Optional<PaymentChannelRow> lockChannel(@Param("channel") String channel);

    @Select("SELECT channel, provider, status, merchant_id, secret_ciphertext, config_json FROM payment_channel ORDER BY channel")
    List<PaymentChannelRow> channels();

    @Select("SELECT COUNT(*) FROM payment_channel WHERE secret_ciphertext IS NOT NULL AND secret_ciphertext <> ''")
    long configuredPaymentSecrets();

    @Update("UPDATE payment_channel SET provider = #{provider}, status = #{status}, merchant_id = #{merchantId},"
            + " secret_env = NULL, secret_ciphertext = #{secretCiphertext}, config_json = #{configJson}, updated_at = #{now} WHERE channel = #{channel}")
    int updateChannel(@Param("channel") String channel, @Param("provider") String provider,
            @Param("status") String status, @Param("merchantId") String merchantId,
            @Param("secretCiphertext") String secretCiphertext, @Param("configJson") String configJson, @Param("now") Instant now);

    @Insert("INSERT INTO purchase_order (order_no, user_id, order_type, sku_version_id, sku_name, amount_minor, currency,"
            + " credit_micro, channel, merchant_id, status, return_context, is_dev, expires_at, created_at, updated_at)"
            + " VALUES (#{o.orderNo}, #{o.userId}, #{o.orderType}, #{o.skuVersionId}, #{o.skuName}, #{o.amountMinor},"
            + " #{o.currency}, #{o.creditMicro}, #{o.channel}, #{o.merchantId}, 'CREATED', #{o.returnContext},"
            + " #{o.isDev}, #{o.expiresAt}, #{now}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("o") OrderRow order, @Param("now") Instant now);

    @Select("SELECT " + ORDER_COLUMNS + " FROM purchase_order WHERE order_no = #{orderNo}")
    Optional<OrderRow> byOrderNo(@Param("orderNo") String orderNo);

    @Select("SELECT " + ORDER_COLUMNS + " FROM purchase_order WHERE order_no = #{orderNo} FOR UPDATE")
    Optional<OrderRow> lockByOrderNo(@Param("orderNo") String orderNo);

    @Select("SELECT " + ORDER_COLUMNS + " FROM purchase_order WHERE user_id = #{userId} ORDER BY id DESC LIMIT #{limit}")
    List<OrderRow> recent(@Param("userId") long userId, @Param("limit") int limit);

    String SEARCH_FILTER = "<where><if test='userId != null'>user_id = #{userId}</if>"
            + "<if test='status != null'> AND status = #{status}</if>"
            + "<if test='start != null'> AND created_at &gt;= #{start}</if>"
            + "<if test='end != null'> AND created_at &lt; #{end}</if></where>";

    @Select("<script>SELECT " + ORDER_COLUMNS + " FROM purchase_order" + SEARCH_FILTER + " ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<OrderRow> searchByDate(@Param("userId") Long userId, @Param("status") String status,
            @Param("start") Instant start, @Param("end") Instant end, @Param("limit") int limit, @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*) FROM purchase_order" + SEARCH_FILTER + "</script>")
    long countByDate(@Param("userId") Long userId, @Param("status") String status,
            @Param("start") Instant start, @Param("end") Instant end);

    default List<OrderRow> search(Long userId, String status, int limit, int offset) {
        return searchByDate(userId, status, null, null, limit, offset);
    }

    default long count(Long userId, String status) {
        return countByDate(userId, status, null, null);
    }

    @Update("UPDATE purchase_order SET status = #{status}, provider_tx_id = COALESCE(#{txId}, provider_tx_id),"
            + " paid_at = COALESCE(#{paidAt}, paid_at), credited_at = COALESCE(#{creditedAt}, credited_at),"
            + " updated_at = #{now} WHERE id = #{id} AND status = #{expected}")
    int transition(@Param("id") long id, @Param("expected") String expected, @Param("status") String status,
            @Param("txId") String providerTxId, @Param("paidAt") Instant paidAt, @Param("creditedAt") Instant creditedAt,
            @Param("now") Instant now);

    /** 待主动确认的易支付订单：近期创建、未到账（含已过期关闭的，以免漏掉迟到的真实付款）。 */
    @Select("SELECT " + ORDER_COLUMNS + " FROM purchase_order WHERE channel = #{channel} AND merchant_id = #{merchantId}"
            + " AND is_dev = 0 AND status IN ('CREATED','PAYING','CLOSED') AND created_at >= #{since} ORDER BY id DESC LIMIT #{limit}")
    List<OrderRow> pendingForQuery(@Param("channel") String channel, @Param("merchantId") String merchantId,
            @Param("since") Instant since, @Param("limit") int limit);

    @Update("UPDATE purchase_order SET status = 'CLOSED', updated_at = #{now} WHERE status IN ('CREATED','PAYING')"
            + " AND expires_at <= #{now}")
    int closeExpired(@Param("now") Instant now);

    @Insert("INSERT INTO payment_callback_log (channel, order_no, provider_tx_id, signature_ok, outcome, created_at)"
            + " VALUES (#{channel}, #{orderNo}, #{txId}, #{signatureOk}, #{outcome}, #{now})")
    int logCallback(@Param("channel") String channel, @Param("orderNo") String orderNo, @Param("txId") String txId,
            @Param("signatureOk") boolean signatureOk, @Param("outcome") String outcome, @Param("now") Instant now);
}
