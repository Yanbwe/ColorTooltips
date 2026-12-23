package org.yanbwe.colortooltips.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.datafixers.util.Either;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.RenderTooltipEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.yanbwe.colortooltips.animation.TooltipAnchor;
import org.yanbwe.colortooltips.animation.TooltipAnimationSystem;
import org.yanbwe.colortooltips.animation.TooltipLockManager;
import org.yanbwe.colortooltips.animation.TooltipState;
import org.yanbwe.colortooltips.animation.TooltipTarget;
import org.yanbwe.colortooltips.config.ConfigManager;
import org.yanbwe.colortooltips.config.ColorFlowAnimator;
import org.yanbwe.colortooltips.config.DynamicColorResolver;
import org.yanbwe.colortooltips.config.StyleDefinition;
import org.yanbwe.colortooltips.tooltip.ColorHeaderComponent;
import org.yanbwe.colortooltips.tooltip.TooltipRenderPolicy;
import org.yanbwe.colortooltips.util.ColorUtils;
import org.yanbwe.colortooltips.util.TooltipRenderer;
import org.yanbwe.colortooltips.util.TooltipTrace;

import java.util.ArrayList;
import java.util.List;

public class TooltipEventHandler {
    private static ItemStack cachedStack = ItemStack.EMPTY;
    private static List<ClientTooltipComponent> cachedComponents = null;
    private static Font cachedFont = null;
    private static ClientTooltipPositioner cachedPositioner = null;
    private static boolean renderedThisFrame = false;
    private static boolean isReplayPhase = false;
    /** 同帧内已渲染的提示框数量，用于检测多提示框场景并绕过共享动画状态 */
    private static int tooltipsRenderedThisFrame = 0;
    private static int lastBorderColor = 0xFFFFFFFF;
    private static int lastBgColor = 0xFF000000;

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onGatherComponents(RenderTooltipEvent.GatherComponents event) {
        if (!ConfigManager.getInstance().isEnabled()) {
            return;
        }

        ItemStack itemStack = event.getItemStack();
        if (itemStack == null || itemStack.isEmpty()) {
            return;
        }

        if (isVirtualItem(itemStack)) {
            return;
        }

        // 让位名单命中：作者已魔改过提示框，保持原版内容一字不动（issue #16）
        if (ConfigManager.getInstance().isTooltipBypassed(itemStack)) {
            return;
        }

        // 仅在真正需要改变布局时才替换原版物品名（物品模型/双行）
        // 变色仅在 header 已创建时生效，不单独触发替换
        StyleDefinition style = ConfigManager.getInstance().getStyleForStack(itemStack, false);
        boolean hasHeaderContent = style.getItemModel().isEnabled()
                || style.getTitleBar().isTwoHeight();
        if (!hasHeaderContent) {
            // 即使不替换物品名，也要检查是否需要添加额外提示文本
            addExtraTooltipLine(event, itemStack, style);
            return;
        }

        var tooltipElements = event.getTooltipElements();

        boolean hasTextComponent = !tooltipElements.isEmpty() && tooltipElements.get(0).left().isPresent();

        if (hasTextComponent) {
            tooltipElements.remove(0);
        }

        ColorHeaderComponent header = new ColorHeaderComponent(itemStack);
        header.setStyleDefinition(style, false);
        tooltipElements.add(0, Either.right(net.minecraft.world.inventory.tooltip.TooltipComponent.class.cast(header)));

        // 额外提示文本：大模型时内嵌渲染，否则作为原生文本行插入
        if (!header.isRenderingExtra()) {
            addExtraTooltipLine(event, itemStack, style);
        }
    }

    private static void addExtraTooltipLine(RenderTooltipEvent.GatherComponents event, ItemStack itemStack, StyleDefinition style) {
        if (!style.getExtraToolTip().isEnabled()) return;
        String content = DynamicColorResolver.resolveDynamicContent(style.getExtraToolTip().getContent(), itemStack);
        if (content == null || content.isEmpty()) return;
        int color = DynamicColorResolver.resolve(style.getExtraToolTip().getContentColor(), itemStack);
        net.minecraft.network.chat.Component text = net.minecraft.network.chat.Component.literal(content)
                .withStyle(net.minecraft.network.chat.Style.EMPTY
                        .withColor(net.minecraft.network.chat.TextColor.fromRgb(color & 0xFFFFFF)));
        event.getTooltipElements().add(1, Either.left(text));
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onRenderTooltipColor(RenderTooltipEvent.Color event) {
        if (!ConfigManager.getInstance().isEnabled()) {
            return;
        }

        var itemStack = event.getItemStack();
        if (itemStack == null || itemStack.isEmpty()) {
            return;
        }

        // 让位名单命中：不覆盖原版边框/背景色（issue #16）
        if (ConfigManager.getInstance().isTooltipBypassed(itemStack)) {
            return;
        }

        // 从样式系统获取边框和背景颜色（通过 DynamicColorResolver 解析，应用 colorModifier）
        StyleDefinition style = ConfigManager.getInstance().getStyleForStack(itemStack, false);

        List<StyleDefinition.FillColorEntry> borderEntries = style.getBorder().getFillColor();
        int borderColor = borderEntries.isEmpty()
            ? DynamicColorResolver.resolve("@rarityCore", itemStack)
            : DynamicColorResolver.resolve(borderEntries.get(0), itemStack);

        List<StyleDefinition.FillColorEntry> bgEntries = style.getBackGround().getFillColor();
        int rawBgColor = bgEntries.isEmpty()
            ? DynamicColorResolver.resolve("@rarityCore", itemStack)
            : DynamicColorResolver.resolve(bgEntries.get(0), itemStack);
        int bgColor = ColorUtils.withAlpha(rawBgColor, (float) style.getBackGround().getOpacity());

        event.setBorderStart(borderColor);
        event.setBorderEnd(borderColor);
        event.setBackgroundStart(bgColor);
        event.setBackgroundEnd(bgColor);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onScreenClose(ScreenEvent.Closing event) {
        cachedStack = ItemStack.EMPTY;
        cachedComponents = null;
        cachedFont = null;
        cachedPositioner = null;
        renderedThisFrame = false;
        isReplayPhase = false;
        tooltipsRenderedThisFrame = 0;
        TooltipAnimationSystem.reset();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onScreenRenderPost(ScreenEvent.Render.Post event) {
        if (!ConfigManager.getInstance().isEnabled()) {
            return;
        }
        // 判定必须在推进帧界线之前：此处比较的是"本帧起始时刻"与"最后渲染时刻"，
        // 相等即表示本帧确实渲染过提示框（同帧多个渲染目标也不会误判）。
        if (!renderedThisFrame) {
            TooltipAnimationSystem.onFrameWithoutLiveItem();
        }
        // 判定完成后才推进帧界线，供下一帧使用
        TooltipAnimationSystem.onFrameStarted();
        if (TooltipTrace.isEnabled()) {
            TooltipTrace.frame();
            TooltipTrace.log("post: renderedThisFrame=" + renderedThisFrame
                    + " tooltipsThisFrame=" + tooltipsRenderedThisFrame
                    + " alpha=" + TooltipAnimationSystem.getAlpha()
                    + " visibleRequested=" + TooltipAnimationSystem.shouldRenderCachedTooltip());
        }
        // 支持纯文本tooltip的重播
        if (!renderedThisFrame
                && TooltipAnimationSystem.shouldRenderCachedTooltip()
                && cachedComponents != null
                && cachedFont != null
                && cachedPositioner != null) {
            isReplayPhase = true;
            TooltipTrace.log("  cached replay begins (alpha=" + TooltipAnimationSystem.getAlpha() + ")");
            renderCustomTooltip(
                    event.getGuiGraphics(),
                    cachedFont,
                    cachedComponents,
                    event.getMouseX(),
                    event.getMouseY(),
                    cachedPositioner,
                    cachedStack,
                    false
            );
            isReplayPhase = false;
        }
        // 多提示框帧污染了共享 ANIMATOR 位置状态，下帧需强制初始化避免重影
        if (tooltipsRenderedThisFrame > 1) {
            TooltipAnimationSystem.setNeedsAnimatorReset(true);
        }
        renderedThisFrame = false;
        tooltipsRenderedThisFrame = 0;
    }

    public static boolean renderCustomTooltip(GuiGraphics graphics, Font font, List<ClientTooltipComponent> components, int x, int y, ClientTooltipPositioner positioner, ItemStack stack) {
        return renderCustomTooltip(graphics, font, components, x, y, positioner, stack, true);
    }

    public static boolean renderCustomTooltip(GuiGraphics graphics, Font font, List<ClientTooltipComponent> components, int x, int y, ClientTooltipPositioner positioner, ItemStack stack, boolean liveRender) {
        // 追踪关闭时不构造字符串，避免热路径产生额外开销
        if (TooltipTrace.isEnabled()) {
            TooltipTrace.log("renderCustomTooltip in: live=" + liveRender + " replay=" + isReplayPhase
                    + " stack=" + (stack == null ? "null" : stack.getItem()) + " components=" + components.size()
                    + " mouse=(" + x + "," + y + ")");
        }
        ConfigManager cm = ConfigManager.getInstance();
        if (!cm.isEnabled()) {
            return false;
        }

        // 让位名单命中：完全不接管，交给原版渲染（issue #16）
        if (cm.isTooltipBypassed(stack)) {
            TooltipTrace.log("  -> return FALSE (bypassed)");
            return false;
        }

        if (components.isEmpty()) {
            TooltipTrace.log("  -> return FALSE (no components)");
            return false;
        }

        boolean isVirtual = isVirtualItem(stack);

        if (isVirtual) {
            TooltipTrace.log("  -> return FALSE (virtual item)");
            return false;
        }

        // 智能判断：检查是否有有效物品
        boolean hasValidItem = TooltipRenderPolicy.hasValidItemStack(stack);
        boolean isTextOnly = !hasValidItem;

        // onlyTextTooltips.enabled=false 时不渲染纯文本提示框（让原版系统处理）
        if (isTextOnly && !cm.isOnlyTextTooltipsEnabled()) {
            TooltipTrace.log("  -> return FALSE (text-only disabled)");
            return false;
        }

        // 关键：根据物品和提示框模式选择当前样式
        StyleDefinition style = cm.getStyleForStack(stack, isTextOnly);

        // 将样式驱动的动画参数同步到动画系统（fadeOutDelay、switchFlashDuration 等）
        TooltipAnimationSystem.applyStyle(style, stack);

        // 跨样式 Crossfade 检测：样式名变化时触发颜色混合过渡
        String currentStyleName = cm.getStyleNameForStack(stack, isTextOnly);
        String lastStyleName = TooltipAnimationSystem.getLastStyleName();
        boolean styleChanged = currentStyleName != null
                && !currentStyleName.equals(lastStyleName)
                && lastStyleName != null; // 首次不计入 crossfade

        // 预解析所有 fillColor 条目（应用 colorModifier + 动态 token 解析）
        int[] borderFillColors = resolveFillColors(style.getBorder().getFillColor(), stack);
        int[] bgFillColors = resolveFillColors(style.getBackGround().getFillColor(), stack);
        int[] titleBarFillColors = resolveFillColors(style.getTitleBar().getFillColor(), stack);

        // 从解析结果中取第一个颜色作为 targetRawBorderColor（供动画系统和单色边框使用）
        int targetRawBorderColor = borderFillColors.length > 0
            ? borderFillColors[0]
            : DynamicColorResolver.resolve("@rarityCore", stack);

        // 更新颜色流动动画引擎（基准 2 秒/周期，帧间插值消除卡顿）
        ColorFlowAnimator animator = cm.getColorFlowAnimator();
        animator.update();
        float flowFraction = animator.getInterpolatedFlowFraction(Minecraft.getInstance().getFrameTime());

        if (liveRender && !isReplayPhase) {
            renderedThisFrame = true;
            tooltipsRenderedThisFrame++;

            // 只要本帧渲染过提示框，就刷新"还活着"的时刻标记。
            // 必须每次渲染都刷新：同帧内可能有多个渲染目标（如 Patchouli 手册先渲染
            // 页面物品栈、后渲染按钮提示框），只记首个会让可见性判定跟着走错目标。
            TooltipAnimationSystem.onTooltipRendered();
            TooltipTrace.log("  live render #" + tooltipsRenderedThisFrame + " textOnly=" + isTextOnly
                    + " hasValidItem=" + hasValidItem);

            // 仅首个提示框更新共享生命周期状态与缓存，避免后续提示框污染：
            // 共享 ANIMATOR 的位置/尺寸状态、以及 ScreenEvent.Render.Post 的缓存重播
            // 都建立在"本帧第一个被渲染的提示框"之上。
            if (tooltipsRenderedThisFrame == 1) {
                if (hasValidItem) {
                    TooltipAnimationSystem.onLiveItemObserved(stack);
                } else {
                    TooltipAnimationSystem.onTextOnlyTooltipObserved();
                }

                // 处理空物品堆
                cachedStack = (stack != null && !stack.isEmpty()) ? stack.copy() : ItemStack.EMPTY;
                cachedComponents = new ArrayList<>(components);
                cachedFont = font;
                cachedPositioner = positioner;
            }
        }

        int contentWidth = 0;
        int contentHeight = 0;
        for (ClientTooltipComponent component : components) {
            contentWidth = Math.max(contentWidth, component.getWidth(font));
            contentHeight += component.getHeight();
        }

        // 标题栏只在有实际额外内容时增加间距
        boolean hasExtraContent = hasValidItem && components.size() > 1;
        int titleBarExtraHeight = hasExtraContent ? 1 : 0;
        int heightAdjust = hasExtraContent ? 0 : -2;

        int borderSize = 1;
        int innerPadding = 2;
        int targetWidth = contentWidth + borderSize * 2 + innerPadding * 2;
        int targetHeight = contentHeight + borderSize * 2 + innerPadding * 2 + heightAdjust;

        var targetPos = positioner.positionTooltip(graphics.guiWidth(), graphics.guiHeight(), x, y, targetWidth, targetHeight);
        boolean isLeft = targetPos.x() + targetWidth / 2 < x;
        TooltipAnchor anchor = isLeft ? TooltipAnchor.RIGHT_TOP : TooltipAnchor.LEFT_TOP;
        float anchorX = isLeft ? targetPos.x() + targetWidth : targetPos.x();
        float rawAnchorY = targetPos.y();

        // 更新锚点并应用滚轮偏移（按住 Shift + 滚动可上下移动提示框）
        TooltipLockManager.onAnchorPositionUpdated(rawAnchorY);
        float anchorY = TooltipLockManager.getLockedAnchorY() + TooltipLockManager.getOffsetY();

        // 纯文本tooltip使用空物品堆
        ItemStack animationStack = hasValidItem ? stack : ItemStack.EMPTY;

        TooltipTarget target = new TooltipTarget(
                targetWidth,
                targetHeight,
                anchorX,
                anchorY,
                anchor,
                targetRawBorderColor,
                TooltipAnimationSystem.computeTargetAlpha()
        );
        // 同帧多提示框时绕过共享 ANIMATOR 的缓动插值，直接构建即时状态避免鬼畜抖动
        TooltipState state;
        if (tooltipsRenderedThisFrame > 1) {
            state = TooltipAnimationSystem.createInstantState(target);
        } else {
            state = TooltipAnimationSystem.update(animationStack, target);
        }

        // 所有提示框都以目标尺寸布局，动画器的宽高只作为整框的视觉尺寸。
        float rawScaleX = state.width / (float) targetWidth;
        float rawScaleY = state.height / (float) targetHeight;
        float scaleX = Float.isFinite(rawScaleX) && rawScaleX > 0.0f ? rawScaleX : 1.0f;
        float scaleY = Float.isFinite(rawScaleY) && rawScaleY > 0.0f ? rawScaleY : 1.0f;
        float renderOriginX = state.anchorX + state.renderOffsetX;
        float renderOriginY = state.anchorY + state.renderOffsetY;
        int width = targetWidth;
        int height = targetHeight;
        int renderX = state.anchor == TooltipAnchor.RIGHT_TOP ? -targetWidth : 0;
        int renderY = 0;
        int borderColor = state.colorArgb;

        // 背景颜色：优先使用解析后的 bgFillColors 第一个颜色作为单色回退
        int bgColor = bgFillColors.length > 0
            ? bgFillColors[0]
            : ColorUtils.withAlpha(DynamicColorResolver.resolve("@rarityCore", stack), 0.8f);
        int darkenedBorderColor = ColorUtils.darkenColor(borderColor, 0.5f);

        float fadeAlpha = state.alpha;

        // 跨样式 Crossfade 触发：记录旧颜色后启动过渡
        if (styleChanged && liveRender && !isReplayPhase) {
            TooltipAnimationSystem.startCrossfade(currentStyleName,
                    lastBorderColor, lastBgColor,
                    borderColor, bgColor);
        }

        // 跨样式 Crossfade 进度（0~1，无活动时为 -1）
        float crossfadeProgress = TooltipAnimationSystem.getCrossfadeProgress();
        boolean crossfading = crossfadeProgress >= 0.0f;

        graphics.pose().pushPose();
        graphics.pose().translate(renderOriginX, renderOriginY, 400.0);
        graphics.pose().scale(scaleX, scaleY, 1.0f);

        int innerX = renderX + borderSize + innerPadding;
        int innerY = renderY + borderSize + innerPadding;

        // 裁剪框使用缩放后的屏幕矩形；内容与边框均按同一比例缩放。
        float scaledWidth = targetWidth * scaleX;
        float scaledHeight = targetHeight * scaleY;
        float scaledLeft = renderOriginX - (state.anchor == TooltipAnchor.RIGHT_TOP ? scaledWidth : 0.0f);
        float scaledTop = renderOriginY;
        int borderMargin = (int) Math.ceil(2.0 * Math.max(scaleX, scaleY)) + 2;
        graphics.enableScissor(
                (int) Math.floor(scaledLeft) - borderMargin,
                (int) Math.floor(scaledTop) - borderMargin,
                (int) Math.ceil(scaledLeft + scaledWidth) + borderMargin,
                (int) Math.ceil(scaledTop + scaledHeight) + borderMargin);

        if (crossfading) {
            // ── 跨样式 Crossfade 渲染：旧层淡出 + 新层淡入 ──
            float oldAlpha = fadeAlpha * (1.0f - crossfadeProgress);
            float newAlpha = fadeAlpha * crossfadeProgress;
            int oldBorder = TooltipAnimationSystem.getCrossfadeOldBorderColor();
            int oldBg = TooltipAnimationSystem.getCrossfadeOldBgColor();
            int newBorder = TooltipAnimationSystem.getCrossfadeNewBorderColor();
            int newBg = TooltipAnimationSystem.getCrossfadeNewBgColor();
            int oldDark = ColorUtils.darkenColor(oldBorder, 0.5f);
            int newDark = ColorUtils.darkenColor(newBorder, 0.5f);

            // 旧层（淡出）
            TooltipRenderer.drawOuterBorder(graphics, renderX, renderY, width, height, oldDark, oldAlpha);
            TooltipRenderer.drawRarityBorder(graphics, renderX, renderY, width, height, oldBorder, oldAlpha);
            TooltipRenderer.drawInnerBorder(graphics, renderX, renderY, width, height, oldDark, oldAlpha);
            graphics.drawManaged(() -> TooltipRenderer.drawBackground(graphics, renderX, renderY, width, height, oldBg, oldAlpha));

            // 新层（淡入）
            TooltipRenderer.drawOuterBorder(graphics, renderX, renderY, width, height, newDark, newAlpha);
            TooltipRenderer.drawRarityBorder(graphics, renderX, renderY, width, height, newBorder, newAlpha);
            TooltipRenderer.drawInnerBorder(graphics, renderX, renderY, width, height, newDark, newAlpha);
            graphics.drawManaged(() -> TooltipRenderer.drawBackground(graphics, renderX, renderY, width, height, newBg, newAlpha));
        } else {
            // ── 正常渲染（无 crossfade）──
            // 绘制边框和背景(使用插值后的尺寸和颜色)
            // 边框：从 border.colorFlowSpeed > 0 判断是否启用流动
            float borderOpacity = (float) style.getBorder().getOpacity();
            if (style.getBorder().getColorFlowSpeed() > 0 && borderFillColors.length > 0) {
                // 流动边框路径：外描边 + 主边框 + 内描边，均使用多色流动，描边颜色统一变暗 0.5x
                // drawGradientScrollingBorder 内部已应用 border.opacity
                int targetW = TooltipAnimationSystem.getTargetWidthInt();
                int targetH = TooltipAnimationSystem.getTargetHeightInt();
                graphics.drawManaged(() -> TooltipRenderer.drawDarkenedGradientScrollingBorder(
                    graphics, renderX - 1, renderY - 1, width + 2, height + 2,
                    borderFillColors, fadeAlpha, targetW, targetH, style.getBorder(), flowFraction, 0.5f));
                graphics.drawManaged(() -> TooltipRenderer.drawGradientScrollingBorder(
                    graphics, renderX, renderY, width, height,
                    borderFillColors, fadeAlpha, targetW, targetH, style.getBorder(), flowFraction));
                graphics.drawManaged(() -> TooltipRenderer.drawDarkenedGradientScrollingBorder(
                    graphics, renderX + 1, renderY + 1, width - 2, height - 2,
                    borderFillColors, fadeAlpha, targetW, targetH, style.getBorder(), flowFraction, 0.5f));
            } else {
                // 静态边框路径：手动应用 border.opacity 到 alpha 通道
                int alphaBorder = (int) (((borderColor >> 24) & 0xFF) * borderOpacity);
                int borderColorStatic = (borderColor & 0x00FFFFFF) | (alphaBorder << 24);
                int alphaDark = (int) (((darkenedBorderColor >> 24) & 0xFF) * borderOpacity);
                int darkenedBorderStatic = (darkenedBorderColor & 0x00FFFFFF) | (alphaDark << 24);
                TooltipRenderer.drawOuterBorder(graphics, renderX, renderY, width, height, darkenedBorderStatic, fadeAlpha);
                TooltipRenderer.drawRarityBorder(graphics, renderX, renderY, width, height, borderColorStatic, fadeAlpha);
                TooltipRenderer.drawInnerBorder(graphics, renderX, renderY, width, height, darkenedBorderStatic, fadeAlpha);
            }

            // 背景：优先使用多色离散段渲染，回退到单色填充
            if (bgFillColors.length > 0) {
                graphics.drawManaged(() -> TooltipRenderer.drawBackground(graphics, renderX, renderY, width, height, bgFillColors, fadeAlpha, style.getBackGround(), flowFraction));
            } else {
                graphics.drawManaged(() -> TooltipRenderer.drawBackground(graphics, renderX, renderY, width, height, bgColor, fadeAlpha));
            }
        }

        // 标题栏：从 titleBar.enabled 判断，纯文本提示框(无有效物品)时强制禁用（crossfade 期间也渲染新标题栏）
        if (hasValidItem && style.getTitleBar().isEnabled() && titleBarFillColors.length > 0) {
            int titleBarH = style.getTitleBar().isTwoHeight() ? 24 : 11;
            float titleAlpha = crossfading ? fadeAlpha * crossfadeProgress : fadeAlpha;
            graphics.drawManaged(() -> TooltipRenderer.drawGradientTitleBar(graphics, renderX, renderY, width, height, titleBarFillColors, titleAlpha, TooltipAnimationSystem.getTargetWidthInt(), TooltipAnimationSystem.getTargetHeightInt(), titleBarH, style.getTitleBar(), flowFraction));
        }

        int componentX = innerX;
        int componentY = innerY;

        for (int i = 0; i < components.size(); i++) {
            if (i == 1) {
                componentY += titleBarExtraHeight;
            }
            ClientTooltipComponent component = components.get(i);
            
            // 通过 Shader 透明度控制组件渲染透明度
            if (fadeAlpha < 0.999f) {
                graphics.flush();
                RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, fadeAlpha);
                graphics.setColor(1.0f, 1.0f, 1.0f, fadeAlpha);
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
            }

            // 渲染文字和图片
            component.renderText(font, componentX, componentY, graphics.pose().last().pose(), graphics.bufferSource());
            component.renderImage(font, componentX, componentY, graphics);

            if (fadeAlpha < 0.999f) {
                graphics.flush();
                RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
                graphics.setColor(1.0f, 1.0f, 1.0f, 1.0f);
                RenderSystem.disableBlend();
            }
            
            componentY += component.getHeight();
        }

        float switchFlashProgress = TooltipAnimationSystem.getSwitchFlashProgress();
        if (switchFlashProgress >= 0.0f) {
            int flashColor = TooltipAnimationSystem.getSwitchFlashColor();
            StyleDefinition.AnimationConfig.SwitchEffectConfig switchEffect = style.getAnimation().getSwitchEffect();
            graphics.drawManaged(() -> TooltipRenderer.drawEntryAnimation(graphics, renderX, renderY, width, height, switchFlashProgress, fadeAlpha, isLeft, switchEffect, flashColor));
        }

        // 在关闭裁剪前提交缓冲区，确保裁剪范围生效
        graphics.flush();
        graphics.disableScissor();

        graphics.pose().popPose();

        // 缓存本帧的渲染颜色，供下一帧 crossfade 检测使用
        if (liveRender && !isReplayPhase && !crossfading) {
            lastBorderColor = borderColor;
            lastBgColor = bgColor;
        }

        return true;
    }

    public static boolean isVirtualItem(ItemStack itemStack) {
        return itemStack != null && !itemStack.isEmpty() && itemStack.getTooltipImage().isPresent();
    }

    /**
     * 批量解析 FillColorEntry 列表，返回已应用 colorModifier 的 ARGB 颜色数组。
     * <p>
     * 对每个 entry 调用 {@link DynamicColorResolver#resolve(StyleDefinition.FillColorEntry, ItemStack)}，
     * 确保动态 token（@rarityCore 等）和 colorModifier（brightness/saturation）都被应用。
     *
     * @param entries   FillColorEntry 列表（可为空）
     * @param itemStack 目标物品栈
     * @return 解析后的 ARGB 颜色数组，entries 为空时返回空数组
     */
    private static int[] resolveFillColors(List<StyleDefinition.FillColorEntry> entries, ItemStack itemStack) {
        if (entries == null || entries.isEmpty()) {
            return new int[0];
        }
        int[] colors = new int[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            colors[i] = DynamicColorResolver.resolve(entries.get(i), itemStack);
        }
        return colors;
    }
}
