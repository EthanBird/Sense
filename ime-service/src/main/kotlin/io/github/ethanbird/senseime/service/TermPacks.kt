package io.github.ethanbird.senseime.service

import io.github.ethanbird.senseime.config.TypingOptions

/** Small, optional domain overlays. They are never written to the personal vocabulary as a batch. */
internal object TermPacks {
    private const val software = """zhinengti=智能体
duozhinengti=多智能体
dayuyanmoxing=大语言模型
daxingyuyanmoxing=大型语言模型
shengchengshirengongzhineng=生成式人工智能
rengongzhineng=人工智能
tishici=提示词
shangxiawen=上下文
gongjudiaoyong=工具调用
jiansuozengqiangshengcheng=检索增强生成
xiangliangshujuku=向量数据库
duomotai=多模态
weidiao=微调
tuili=推理
shenduxuexi=深度学习
jiqixuexi=机器学习
cixing=词性
ciku=词库
jiekou=接口
shenfenrenzheng=身份认证
kaiyuan=开源
banbenkongzhi=版本控制
daimashencha=代码审查
bingfa=并发
xiecheng=协程
bianyi=编译
huiguiceshi=回归测试
huancun=缓存
yidongduan=移动端
shurufa=输入法
liushishuchu=流式输出
houtaifuwu=后台服务
duohuihua=多会话
kuahuihua=跨会话"""
    private const val finance = """xianhuohuangjin=现货黄金
huangjinjiage=黄金价格
guojijinjia=国际金价
meiyuanzhishu=美元指数
waihui=外汇
jijinyue=基金余额
jiaoyisuo=交易所
jiaoyiri=交易日
chengjiaoliang=成交量
chengjiaoe=成交额
kaipanjia=开盘价
shoupanjia=收盘价
zhisun=止损
zhiying=止盈
fengxiankongzhi=风险控制
zichanpeizhi=资产配置
lianghuajiaoyi=量化交易
huice=回测
huiche=回撤
zuidahuiche=最大回撤
shouyilv=收益率
bodonglv=波动率
zhishujijin=指数基金
qiquan=期权
qihuo=期货
huilv=汇率
yingkui=盈亏
chicang=持仓
pingcang=平仓
jiaoge=交割"""
    fun merge(options: TypingOptions): String {
        if (!options.technicalTerms && !options.financeTerms) return options.shortcuts
        val excluded = options.shortcuts.lineSequence().filter { it.startsWith("!") }
            .map { it.drop(1) }.toSet()
        fun StringBuilder.addTerms(pack: String) {
            pack.lineSequence().filterNot { it in excluded }.forEach { append('\n').append(it) }
        }
        return buildString {
            append(options.shortcuts)
            if (options.technicalTerms) addTerms(software)
            if (options.financeTerms) addTerms(finance)
        }
    }
}
