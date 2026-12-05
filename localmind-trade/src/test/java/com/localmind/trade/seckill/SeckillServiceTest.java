package com.localmind.trade.seckill;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.merchant.service.MerchantService;
import com.localmind.trade.product.entity.Product;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.seckill.dto.SeckillActivityRequest;
import com.localmind.trade.seckill.dto.SeckillActivityResponse;
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.mapper.SeckillActivityMapper;
import com.localmind.trade.seckill.service.SeckillService;
import com.localmind.trade.seckill.support.SeckillStatus;
import com.localmind.trade.shop.service.ShopService;
import com.localmind.trade.support.TradeStatus;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TR-33：秒杀活动创建、公开列表、详情的业务规则。
 */
@ExtendWith(MockitoExtension.class)
class SeckillServiceTest {

    private static final Long MERCHANT_USER_ID = 10L;
    private static final Long SHOP_ID = 100L;
    private static final Long OTHER_SHOP_ID = 200L;
    private static final Long PRODUCT_ID = 1000L;
    private static final Long OTHER_PRODUCT_ID = 1001L;
    private static final Long ACTIVITY_ID = 5000L;
    private static final LocalDateTime START_AT = LocalDateTime.of(2026, 12, 6, 10, 0);
    private static final LocalDateTime END_AT = LocalDateTime.of(2026, 12, 6, 12, 0);

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        // LambdaQueryWrapper 渲染 SQL 段需要 MyBatis-Plus 列缓存，纯 Mockito 单测手动初始化
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, SeckillActivity.class);
    }

    @Mock
    private SeckillActivityMapper seckillActivityMapper;

    @Mock
    private ProductMapper productMapper;

    @Mock
    private MerchantService merchantService;

    @Mock
    private ShopService shopService;

    @InjectMocks
    private SeckillService seckillService;

    /* ---------------- create ---------------- */

    @Test
    void createShouldPersistOnlineActivityWithProductSnapshot() {
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(PRODUCT_ID, SHOP_ID, "50.00"));
        when(seckillActivityMapper.insert(any(SeckillActivity.class))).thenAnswer(invocation -> {
            SeckillActivity saved = invocation.getArgument(0);
            saved.setId(ACTIVITY_ID);
            return 1;
        });

        SeckillActivityResponse response = seckillService.create(
                MERCHANT_USER_ID, SHOP_ID, request("30.00", 5, START_AT, END_AT));

        assertThat(response.id()).isEqualTo(ACTIVITY_ID);
        assertThat(response.shopId()).isEqualTo(SHOP_ID);
        assertThat(response.productId()).isEqualTo(PRODUCT_ID);
        assertThat(response.productName()).isEqualTo("招牌牛肉面");
        assertThat(response.seckillPrice()).isEqualByComparingTo("30.00");
        assertThat(response.stock()).isEqualTo(5);
        assertThat(response.startAt()).isEqualTo(START_AT);
        assertThat(response.endAt()).isEqualTo(END_AT);
        assertThat(response.status()).isEqualTo(SeckillStatus.ONLINE);

        ArgumentCaptor<SeckillActivity> captor = ArgumentCaptor.forClass(SeckillActivity.class);
        verify(seckillActivityMapper).insert(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(SeckillStatus.ONLINE);

        // 先校验商家资质，再校验店铺归属
        verify(merchantService).requireApproved(MERCHANT_USER_ID);
        verify(shopService).requireOwned(MERCHANT_USER_ID, SHOP_ID);
    }

    @Test
    void createShouldRejectProductOwnedByAnotherShop() {
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(PRODUCT_ID, OTHER_SHOP_ID, "50.00"));

        assertThatThrownBy(() -> seckillService.create(
                MERCHANT_USER_ID, SHOP_ID, request("30.00", 5, START_AT, END_AT)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(ex.getMessage()).isEqualTo("商品不属于该店铺");
                });

        verify(seckillActivityMapper, never()).insert(any(SeckillActivity.class));
    }

    @Test
    void createShouldRejectSeckillPriceNotLowerThanOriginalPrice() {
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(PRODUCT_ID, SHOP_ID, "50.00"));

        assertThatThrownBy(() -> seckillService.create(
                MERCHANT_USER_ID, SHOP_ID, request("50.00", 5, START_AT, END_AT)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(ex.getMessage()).isEqualTo("秒杀价必须低于商品原价");
                });

        verify(seckillActivityMapper, never()).insert(any(SeckillActivity.class));
    }

    @Test
    void createShouldRejectEndAtNotAfterStartAt() {
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(PRODUCT_ID, SHOP_ID, "50.00"));

        assertThatThrownBy(() -> seckillService.create(
                MERCHANT_USER_ID, SHOP_ID, request("30.00", 5, START_AT, START_AT)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(ex.getMessage()).isEqualTo("结束时间必须晚于开始时间");
                });

        verify(seckillActivityMapper, never()).insert(any(SeckillActivity.class));
    }

    @Test
    void createShouldRejectOffShelfProduct() {
        Product offShelf = product(PRODUCT_ID, SHOP_ID, "50.00");
        offShelf.setStatus(TradeStatus.PRODUCT_OFF_SHELF);
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(offShelf);

        assertThatThrownBy(() -> seckillService.create(
                MERCHANT_USER_ID, SHOP_ID, request("30.00", 5, START_AT, END_AT)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(ex.getMessage()).isEqualTo("商品已下架，不能创建秒杀活动");
                });

        verify(seckillActivityMapper, never()).insert(any(SeckillActivity.class));
    }

    /* ---------------- public list ---------------- */

    @Test
    @SuppressWarnings("unchecked")
    void pageByShopShouldQueryOnlyOnlineAndNotEndedActivities() {
        SeckillActivity first = activity(ACTIVITY_ID, PRODUCT_ID, START_AT);
        SeckillActivity second = activity(ACTIVITY_ID + 1, OTHER_PRODUCT_ID, START_AT.plusHours(1));
        when(seckillActivityMapper.selectPage(any(Page.class), any())).thenAnswer(invocation -> {
            Page<SeckillActivity> pager = invocation.getArgument(0);
            pager.setRecords(List.of(first, second));
            pager.setTotal(2);
            return pager;
        });
        when(productMapper.selectBatchIds(anyCollection())).thenReturn(List.of(
                product(PRODUCT_ID, SHOP_ID, "50.00"),
                product(OTHER_PRODUCT_ID, SHOP_ID, "20.00", "冰美式")));

        PageResult<SeckillActivityResponse> result = seckillService.pageByShop(SHOP_ID, 1, 500);

        // size 上限 100：请求 500 实际只查 100 条
        assertThat(result.size()).isEqualTo(100);
        assertThat(result.total()).isEqualTo(2);
        assertThat(result.records()).extracting(SeckillActivityResponse::productName)
                .containsExactly("招牌牛肉面", "冰美式");

        ArgumentCaptor<Page<SeckillActivity>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        ArgumentCaptor<LambdaQueryWrapper<SeckillActivity>> queryCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(seckillActivityMapper).selectPage(pageCaptor.capture(), queryCaptor.capture());

        assertThat(pageCaptor.getValue().getSize()).isEqualTo(100);
        String sql = queryCaptor.getValue().getSqlSegment().toLowerCase();
        assertThat(sql).contains("shop_id", "status", "end_at", "order by start_at", "id asc");

        Map<String, Object> params = queryCaptor.getValue().getParamNameValuePairs();
        assertThat(params.values()).contains(SHOP_ID, SeckillStatus.ONLINE);
        assertThat(params.values().stream().anyMatch(value -> value instanceof LocalDateTime)).isTrue();
    }

    /* ---------------- detail ---------------- */

    @Test
    void detailShouldReturnProductName() {
        when(seckillActivityMapper.selectById(ACTIVITY_ID))
                .thenReturn(activity(ACTIVITY_ID, PRODUCT_ID, START_AT));
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(PRODUCT_ID, SHOP_ID, "50.00"));

        SeckillActivityResponse response = seckillService.detail(ACTIVITY_ID);

        assertThat(response.id()).isEqualTo(ACTIVITY_ID);
        assertThat(response.productName()).isEqualTo("招牌牛肉面");
        assertThat(response.status()).isEqualTo(SeckillStatus.ONLINE);
    }

    @Test
    void detailShouldThrowNotFoundWhenActivityMissing() {
        when(seckillActivityMapper.selectById(ACTIVITY_ID)).thenReturn(null);

        assertThatThrownBy(() -> seckillService.detail(ACTIVITY_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
                    assertThat(ex.getMessage()).isEqualTo("活动不存在");
                });

        verifyNoInteractions(productMapper);
    }

    /* ---------------- fixtures ---------------- */

    private static SeckillActivityRequest request(String price, int stock,
                                                  LocalDateTime startAt, LocalDateTime endAt) {
        return new SeckillActivityRequest(PRODUCT_ID, new BigDecimal(price), stock, startAt, endAt);
    }

    private static Product product(Long id, Long shopId, String price) {
        return product(id, shopId, price, "招牌牛肉面");
    }

    private static Product product(Long id, Long shopId, String price, String name) {
        Product product = new Product();
        product.setId(id);
        product.setShopId(shopId);
        product.setName(name);
        product.setPrice(new BigDecimal(price));
        product.setStock(100);
        product.setStatus(TradeStatus.PRODUCT_ON_SHELF);
        product.setVersion(0);
        return product;
    }

    private static SeckillActivity activity(Long id, Long productId, LocalDateTime startAt) {
        SeckillActivity activity = new SeckillActivity();
        activity.setId(id);
        activity.setShopId(SHOP_ID);
        activity.setProductId(productId);
        activity.setSeckillPrice(new BigDecimal("30.00"));
        activity.setStock(5);
        activity.setStartAt(startAt);
        activity.setEndAt(startAt.plusHours(2));
        activity.setStatus(SeckillStatus.ONLINE);
        return activity;
    }
}
