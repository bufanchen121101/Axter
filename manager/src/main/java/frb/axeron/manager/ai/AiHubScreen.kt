package frb.axeron.manager.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Api
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.generated.destinations.AIMainScreenDestination
import com.ramcosta.composedestinations.generated.destinations.AiAdvancedScreenDestination
import com.ramcosta.composedestinations.generated.destinations.AiMemoryScreenDestination
import com.ramcosta.composedestinations.generated.destinations.ChatSettingsScreenDestination
import com.ramcosta.composedestinations.generated.destinations.CloudModelScreenDestination
import com.ramcosta.composedestinations.generated.destinations.DiagnosticScreenDestination
import com.ramcosta.composedestinations.generated.destinations.UsageStatsScreenDestination
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import frb.axeron.manager.ui.component.LocalBottomBarInset

/**
 * AI 设置中心（1.4.0）。
 *
 * 设计口径：
 *  - 这里只做「入口聚合」，不复制任何开关控件 —— 每个开关仍然只有一份实现，
 *    避免同一个设置在两处各存一份状态、互相打架。
 *  - 入口顺序按使用频率排：模型 → 对话参数 → 语音 → 数据排障。
 *  - 首屏卡片直接回答「现在到底在用哪个模型」，省掉进二级页确认这一步。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun AiHubScreen(navigator: DestinationsNavigator) {
    val bottomInset = LocalBottomBarInset.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AI 设置") },
                navigationIcon = {
                    IconButton(onClick = { navigator.navigateUp() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { pv ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(pv),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = bottomInset + 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { AiOverviewCard() }

            // 【1.5.0】密钥状态卡（不再是开关）：官方免费云端 AI 已移除，只展示用户自己的配置状态
            item { KeySourceCard(onOpenCustom = { navigator.navigate(CloudModelScreenDestination) }) }

            item {
                HubGroup(title = "模型与推理") {
                    HubRow(
                        icon = Icons.Filled.AutoAwesome,
                        title = "AI 引擎",
                        desc = "安全引擎总开关、微分析、插件问答",
                        onClick = { navigator.navigate(AIMainScreenDestination) },
                    )
                    HubDivider()
                    HubRow(
                        icon = Icons.Filled.Api,
                        title = "模型与参数配置",
                        desc = "自定义 API 网址、Key、提供商与模型识别",
                        onClick = { navigator.navigate(CloudModelScreenDestination) },
                    )
                    HubDivider()
                    HubRow(
                        icon = Icons.Filled.Forum,
                        title = "对话与推理参数",
                        desc = "温度、历史条数、超时重试、流式输出、思考模式与推理等级",
                        onClick = { navigator.navigate(ChatSettingsScreenDestination) },
                    )
                }
            }

            item {
                // 【1.4.2】原来「语音服务配置」「Waifu 模式」是两个入口指向同一页，合并成一个
                HubGroup(title = "语音与呈现") {
                    HubRow(
                        icon = Icons.Filled.RecordVoiceOver,
                        title = "语音与呈现",
                        desc = "系统 TTS 自动朗读、语速调节、按句分段",
                        onClick = { navigator.navigate(AiAdvancedScreenDestination) },
                    )
                }
            }

            item {
                HubGroup(title = "数据与排障") {
                    HubRow(
                        icon = Icons.Filled.Psychology,
                        title = "AI 记忆",
                        desc = "每个模块一份记忆文件；点进去是互相关联的记忆网",
                        onClick = { navigator.navigate(AiMemoryScreenDestination) },
                    )
                    HubDivider()
                    HubRow(
                        icon = Icons.Filled.BarChart,
                        title = "用量与性能",
                        desc = "调用次数、Token 估算、7 日趋势、内存与存储",
                        onClick = { navigator.navigate(UsageStatsScreenDestination) },
                    )
                    HubDivider()
                    HubRow(
                        icon = Icons.Filled.BugReport,
                        title = "诊断与维护",
                        desc = "复制诊断信息（不含密钥）、重置对话偏好、清空对话记录",
                        onClick = { navigator.navigate(DiagnosticScreenDestination) },
                    )
                }
            }

        }
    }
}

/** 首屏总览：一句话说清「对话走哪条链路、制作模块用哪个模型」。 */
@Composable
private fun AiOverviewCard() {
    val scheme = MaterialTheme.colorScheme
    // 【1.5.0】只剩一条聊天路由：用户自己填的 API 密钥（官方免费云端 AI 已移除）。
    val ready = AIConfigStore.hasCustomCloudConfig
    val llm = AIConfigStore.cloudModelName?.takeIf { it.isNotBlank() }
        ?: AIConfigStore.generalModel

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                brush = Brush.linearGradient(
                    listOf(scheme.primaryContainer, scheme.tertiaryContainer)
                ),
                shape = RoundedCornerShape(24.dp),
            )
            .padding(20.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Security,
                    contentDescription = null,
                    tint = scheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "AI 能力总览",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onPrimaryContainer.copy(alpha = 0.9f),
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = if (ready) "对话与通用功能 · 自定义 API" else "对话与通用功能 · 未配置",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = if (!ready) {
                    "请到「云端模型」填写网址与 Key"
                } else if (llm.isBlank()) {
                    "已填网址与 Key，模型名留空"
                } else {
                    llm
                },
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onPrimaryContainer.copy(alpha = 0.75f),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "制作模块识图 · 官方 nemotron",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = AIConfigStore.OFFICIAL_VISION_MODEL +
                    "（唯一保留的官方云端能力）",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onPrimaryContainer.copy(alpha = 0.75f),
            )
            // 路由、思考与 Max 状态不在总览卡片底部重复展示。
        }
    }
}

/**
 * 密钥来源状态卡。
 *
 * 【1.5.0】旧「使用自定义 API 密钥」总开关已移除：官方免费云端 AI 删除后，
 * 密钥来源只有一种——用户自己填的 API。这里只做状态展示与未配置时的引导。
 */
@Composable
private fun KeySourceCard(onOpenCustom: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ready = AIConfigStore.hasCustomCloudConfig
    val model = AIConfigStore.cloudModelName?.takeIf { it.isNotBlank() } ?: AIConfigStore.generalModel
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = scheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .background(scheme.primaryContainer.copy(alpha = 0.55f), RoundedCornerShape(11.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Key,
                        contentDescription = null,
                        tint = scheme.onPrimaryContainer,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "API 密钥由你自己提供",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "官方免费云端 AI 已移除；所有 AI 功能都用这里填的密钥",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = when {
                    !ready -> "未配置：AI 功能不可用，请填写网址与 Key"
                    model.isBlank() -> "已填网址与 Key，模型名留空（将用「云端模型」页所选模型）"
                    else -> "当前：$model"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (ready) scheme.onSurfaceVariant else scheme.error,
            )
            if (!ready) {
                TextButton(onClick = onOpenCustom) { Text("去填写网址与 Key") }
            }
        }
    }
}

@Composable
private fun HubGroup(title: String, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 3.dp, height = 13.dp)
                    .background(scheme.primary, RoundedCornerShape(2.dp)),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurfaceVariant,
            )
        }
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = scheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column { content() }
        }
    }
}

@Composable
private fun HubRow(
    icon: ImageVector,
    title: String,
    desc: String,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(scheme.primaryContainer.copy(alpha = 0.55f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = scheme.onPrimaryContainer,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = desc,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = scheme.onSurfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun HubDivider() {
    Box(
        modifier = Modifier
            .padding(start = 62.dp, end = 14.dp)
            .fillMaxWidth()
            .height(0.7.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    )
}
