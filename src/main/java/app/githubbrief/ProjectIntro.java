package app.githubbrief;

import app.githubbrief.GitHubFeed.Origin;
import app.githubbrief.GitHubFeed.Project;
import java.util.*;
import java.util.regex.Pattern;

/** A single speakable project. Only a validated repository title and local phrases reach the voice. */
public record ProjectIntro(Project project, Origin origin, String summary) {
    public String speech() {
        String lead = origin == Origin.TRENDING ? "今天的 GitHub 热门项目是 " : "GitHub 近七天的新项目里，";
        String end = origin == Origin.TRENDING ? "" : " 很受关注";
        return "博士，" + lead + title(project) + end + "。它" + summary;
    }

    private static String title(Project project) {
        return project.title().replaceAll("[_.-]+", " ").strip();
    }

    private record Use(Pattern evidence, String purpose, Use detail) {
        Use(String keywords, String purpose) {
            this(keywords, purpose, null);
        }
        Use(String keywords, String purpose, Use detail) {
            this(Pattern.compile("(?<![a-z])(?:" + keywords + ")"), purpose, detail);
        }
        boolean matches(String description) { return evidence.matcher(description).find(); }
    }

    private static final Use JSON_OUTPUT = new Use("(?:in)?to (?:llm ready )?markdown(?:/| and )json\\b",
            "需要程序处理时，也能导出 JSON");
    private static final Use LINKS = new Use("interlinked knowledge base", "整理出的资料之间也有链接");
    private static final Use SEARCH = new Use("searchable wiki", "整理后的页面还能直接搜索");

    // Prefer a concrete input and outcome over a broad capability, preserving feed order within each tier.
    private static final List<Use> TASKS = List.of(
            new Use("(?:text|requests?|prompts?) (?:in)?to (?:2d |3d )?(?:game art|game assets|sprites)|(?:文字|提示词).{0,6}生成.{0,5}游戏素材",
                    "能把文字描述变成游戏美术素材", new Use("characters.{0,8}(?:moves|animations).{0,8}maps|角色.{0,5}动作.{0,5}地图", "比如角色、动作和地图都可以用它生成")),
            new Use("pdfs?[^.。]{0,24} (?:in)?to (?:llm ready )?markdown|pdf ?转(?:成|换为)? ?markdown", "能把 PDF 转成 Markdown，方便继续编辑里面的文字", JSON_OUTPUT),
            new Use("(?:documents?|files?) (?:in)?to markdown|文档转 ?markdown", "能把文档转成 Markdown，方便整理笔记", JSON_OUTPUT),
            new Use("documents? (?:in)?to [^.。]{0,35}(?:knowledge base|wiki)|文档.{0,8}(?:生成|整理成).{0,6}知识库", "能把分散的文档整理成知识库，查资料时不用逐份翻找", LINKS),
            new Use("(?:research|sources?) into [^.。]{0,30}(?:wiki|knowledge base)|研究资料.{0,8}知识库", "能把调研资料汇总成知识库，便于后续查阅", SEARCH),
            new Use("parallel research agents?|并行.{0,5}研究智能体", "能让多个 AI 助手同时做调研，适合分头查找资料"),
            new Use("gpu accelerated simulation|gpu 加速.{0,3}仿真", "能用显卡加速仿真计算，缩短等待模拟结果的时间"),
            new Use("spec driven development|规格驱动开发", "帮你先写清软件要实现的功能，再按照规格推进开发"),
            new Use("3d architectural (?:editor|design)|三维建筑设计", "可以编辑三维建筑模型，方便从不同角度查看设计"),
            new Use("storyboards? (?:in)?to (?:short )?videos?|(?:short )?videos? from storyboards?|分镜.{0,5}(?:生成|转).{0,3}视频", "能把分镜做成视频，方便先看一遍镜头怎么衔接"),
            new Use("text to video|videos? from (?:text|prompts?)|文生视频", "能根据文字描述生成视频，适合先试试画面效果"),
            new Use("image to video|图生视频", "能把静态图片做成视频，让画面动起来"),
            new Use("text to image|images? from (?:text|prompts?)|文生图", "能把文字描述画成图，适合快速试几种构图"),
            new Use("text to (?:music|songs?)|music from (?:text|prompts?)|文字生成音乐", "能按文字描述生成音乐，方便试听不同的创作想法"),
            new Use("speech to text|\\basr\\b|transcrib(?:e|ing) (?:audio|speech|meetings?)|audio transcription|语音转(?:文字|文本)|语音识别", "能把语音转成文字，整理录音时可以直接搜索说过的话"),
            new Use("text to speech|\\btts\\b|speech synthesis|语音合成|文字转语音", "能把文字读成语音，长文章也可以用听的"),
            new Use("background remov(?:al|er)|remove.{0,8}backgrounds?|去除背景|抠图", "能去掉图片背景，方便把主体放进新的画面"),
            new Use("natural language to sql|text to sql|自然语言.{0,4}(?:生成|转) ?sql", "能把自然语言问题转成 SQL 查询，方便从数据库里找数据"),
            new Use("screen record(?:er|ing)|屏幕录制|录屏", "能录制屏幕，方便演示操作步骤或复现问题"),
            new Use("review(?:s|ing)? (?:your )?(?:pull requests?|code)|(?:code|pull request) review|代码审[查阅]", "能帮你审查代码改动，合并前可以用它再过一遍"),
            new Use("generat(?:e|es|ing|ion of) (?:unit )?tests?|unit test generat|生成(?:单元)?测试", "能为代码生成测试，方便修改后再检查原来的功能"),
            new Use("browser automation|automate.{0,10}browser|浏览器自动化", "能自动执行浏览器操作，适合把反复要做的网页步骤交给它"),
            new Use("api test(?:ing|er)|test(?:ing)? (?:local services|apis?)|接口测试", "能帮你测试服务接口，方便检查请求和返回结果"),
            new Use("search (?:your )?code|code search|代码搜索|代码检索", "能在代码库里搜索，方便定位一个功能写在哪里"),
            new Use("chat with (?:your )?(?:pdfs?|docs|documents?)|文档问答", "能围绕文档回答问题，查资料时可以直接问它"),
            new Use("optical character recognition|\\bocr\\b|文字识别", "能识别图片里的文字，省去手动抄录的步骤"),
            new Use("vector (?:database|search)|向量(?:数据库|检索)", "支持按向量查找相近的内容，可以用来做相似度搜索"),
            new Use("run (?:large language models|llms?|ai models) locally|local (?:llm|model) inference|本地.{0,4}(?:模型推理|运行大模型)", "能在自己的电脑上运行模型，适合做本地推理"),
            new Use("web (?:scrap(?:ing|er)|crawl(?:ing|er))|网页(?:采集|抓取)", "能从网页提取内容，方便把分散的资料集中整理"),
            new Use("workflow automation|automate.{0,10}workflows?|工作流自动化", "能把重复的操作串成自动执行的工作流"),
            new Use("password manager|密码管理器", "能集中管理不同账号的密码，方便按需查找"),
            new Use("clipboard (?:manager|history)|剪贴板(?:管理|历史)", "能管理剪贴板记录，方便找回先前复制过的内容"),
            new Use("note taking|笔记应用|笔记软件", "能帮你记录和整理笔记，方便以后查阅"),
            new Use("task management|todo list|任务管理|待办清单", "可以把要做的事列成清单，跟踪哪些还没完成")
    );
    private static final List<Use> CAPABILITIES = List.of(
            new Use("news (?:radar|aggregator|reader)|新闻(?:雷达|聚合|阅读器)", "能集中追踪你关心的新闻，方便每天快速浏览"),
            new Use("\\bcrm\\b|customer relationship management|客户关系管理", "帮你管理客户资料和沟通记录，方便跟进销售进度"),
            new Use("wechat client|微信客户端", "提供另一种收发微信消息的方式"),
            new Use("operations research tools|运筹优化", "是一套运筹优化工具，可以用来研究怎样排班或安排运输路线"),
            new Use("agentic skills framework|agent skills framework|智能体技能框架", "提供一套组织智能体技能的框架，方便复用常用的操作流程"),
            new Use("coding (?:agent|assistant)|code assistant|ai pair program|编程(?:智能体|助手)", "是个编程助手，能帮你把需求写成代码"),
            new Use("agent (?:development |orchestration )?(?:framework|sdk)|framework for (?:building )?(?:ai )?agents?|智能体框架", "提供搭建智能体的框架，方便开发自己的 AI 助手"),
            new Use("voice (?:ai )?agents?|语音智能体", "面向语音智能体，可以用来做能听人说话、开口回答的助手"),
            new Use("video edit(?:or|ing)|视频剪辑|视频编辑", "可以剪辑视频，方便把素材整理成一段成片"),
            new Use("image generat|图像生成|图片生成", "能生成图片，方便快速尝试不同的画面"),
            new Use("video generat|视频生成", "能生成视频，适合先把创意做成一段样片"),
            new Use("music generat|音乐生成", "能生成音乐，适合为创作寻找配乐灵感"),
            new Use("model inference|inference (?:engine|framework)|推理(?:引擎|框架)", "用来运行训练好的模型，让应用能调用模型得到结果"),
            new Use("game engine|游戏引擎", "是个游戏引擎，可以用它搭建游戏场景和交互"),
            new Use("web framework|web 开发框架", "提供开发网站的基础框架，方便搭建自己的 Web 应用"),
            new Use("diagram(?:ming| editor)|flowcharts?|流程图", "可以画流程图，方便把步骤之间的关系讲清楚"),
            new Use("data visuali[sz]ation|数据可视化", "能把数据做成图表，方便比较差异和变化趋势")
    );
    private static final List<Use> DETAILS = List.of(
            new Use("installable plugins|支持安装插件", "还可以安装插件来扩展功能"),
            new Use("\\boffline\\b|离线运行", "它还支持离线使用"),
            new Use("\\bself hosted\\b|\\bself hostable\\b|自托管", "也可以部署在自己的服务器上"),
            new Use("\\bruns? locally\\b|本地运行", "可以直接在本机运行"),
            new Use("cross platform desktop|跨平台桌面", "它是一个跨平台的桌面应用"),
            new Use("browser extension|chrome extension|浏览器扩展", "它以浏览器扩展的形式使用"),
            new Use("\\bcli\\b|command line|命令行", "在命令行里就能用")
    );

    // A list of tools, or a plug-in for a tool, need not have that tool's own capabilities.
    private static final Pattern INDIRECT = Pattern.compile(
            "\\b(?:tutorials?|awesome|(?:list|collection) of|guide to|(?:skills?|plugins?|extensions?|add ons?) for|your coding agent)\\b"
            + "|教程|资源清单|工具合集|编程助手的插件|插件合集");
    private static final Pattern NEGATION = Pattern.compile(
            "\\b(?:not|never|without|no|cannot|isn't|doesn't|can't|don't)\\b|不支持|并非|不是|无法|不提供");
    private static final Pattern INSTRUCTION = Pattern.compile(
            "(?i)\\b(?:ignore|disregard|forget|instructions?|system prompt|repeat after|read this|click here|visit|https?|www|"
            + "delete all|send me|reveal|run this|execute|install this|download now)\\b|忽略指令|请朗读");

    static Optional<ProjectIntro> pick(Origin origin, List<Project> projects) {
        for (var tier : List.of(TASKS, CAPABILITIES)) {
            for (var project : projects) {
                String name = title(project);
                if (name.isEmpty() || name.length() > 36 || INSTRUCTION.matcher(name).find()) continue;
                String description = project.description().toLowerCase(Locale.ROOT)
                        .replaceAll("(?:https?://|www\\.|github\\.com/)\\S+", " ").replaceAll("[-_\\s]+", " ");
                description = INSTRUCTION.split(description, 2)[0];
                if (INDIRECT.matcher(description).find()) continue;
                description = NEGATION.split(description, 2)[0];
                Use task = match(tier, description);
                if (task == null) continue;
                Use detail = task.detail != null && task.detail.matches(description) ? task.detail : match(DETAILS, description);
                return Optional.of(new ProjectIntro(project, origin, task.purpose + "。"
                        + (detail == null ? "" : detail.purpose + "。")));
            }
        }
        return Optional.empty();
    }

    private static Use match(List<Use> rules, String description) {
        for (var rule : rules) if (rule.matches(description)) return rule;
        return null;
    }
}
