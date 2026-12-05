package com.localmind.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * 模块依赖方向约束（BS-12）。
 *
 * <p>Maven 的模块依赖是单向的（admin → ai → trade → common），但编译期能过不代表
 * 依赖方向永远正确：只要有人在 trade 里 import 了 ai 的类，Maven 就会出现环形依赖，
 * 而单模块编译时未必立刻暴露。这里把约定固化成测试，改坏时在 CI 就红灯。
 */
@AnalyzeClasses(packages = "com.localmind", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    /**
     * trade 是最底层业务域，ai 依赖 trade；反向依赖会形成模块环。
     */
    @ArchTest
    static final ArchRule trade_must_not_depend_on_ai = noClasses()
            .that().resideInAPackage("com.localmind.trade..")
            .should().dependOnClassesThat().resideInAnyPackage("com.localmind.ai..")
            .because("ai 依赖 trade，trade 再依赖 ai 会形成 Maven 模块环");

    /**
     * ai 只暴露领域对象与 Flux，不依赖启动模块（Web 装配、配置、控制器）与后台模块。
     *
     * <p>注意这里约束的是本仓库的 {@code com.localmind.bootstrap}，
     * 不是 {@code org.springframework.web}：ai 自身的 ChatController 本来就要用
     * Spring MVC 注解，禁止 Spring Web 反而会把合法用法判成违规。
     */
    @ArchTest
    static final ArchRule ai_must_not_depend_on_bootstrap = noClasses()
            .that().resideInAPackage("com.localmind.ai..")
            .should().dependOnClassesThat().resideInAnyPackage("com.localmind.bootstrap..", "com.localmind.admin..")
            .because("ai 被 bootstrap/admin 依赖，反向依赖会形成模块环");

    /**
     * Controller 只依赖 Service，Mapper 属于持久层细节，不允许穿透到 Web 层。
     */
    @ArchTest
    static final ArchRule controllers_must_not_depend_on_mappers = noClasses()
            .that().haveSimpleNameEndingWith("Controller")
            .should().dependOnClassesThat().haveSimpleNameEndingWith("Mapper")
            .because("Controller 只做参数校验与编排，数据访问应封装在 Service 里");
}
