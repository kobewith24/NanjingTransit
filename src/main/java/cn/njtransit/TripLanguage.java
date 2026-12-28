package cn.njtransit;

import java.text.Normalizer;
import java.time.*;
import java.util.*;
import java.util.regex.*;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** A turn is a patch, never a replacement for the previous confirmed journey. */
final class TripLanguage {
    enum Intent { PLAN, COMPARE, DELAY, TRAINS, RESTORE, ADOPT }
    record Meaning(String origin, String destination, String preference, String rail, String action) {}
    interface Interpreter {
        Meaning interpret(String phrase);
        default Meaning preference(String phrase) { return interpret(phrase); }
    }
    static final class Change {
        Intent intent = Intent.PLAN;
        String origin, destination, rail, preference, station;
        LocalDate day, deadlineDay;
        LocalTime departure, deadline;
        Integer maxWalk, maxTransfers, late;
        boolean clearDeadline, clearTransfers, now, usedAi, nextDay, spokenHour;
        boolean hasSlots() {
            return origin!=null || destination!=null || rail!=null || preference!=null
                || day!=null || departure!=null || deadline!=null || maxWalk!=null
                || maxTransfers!=null || clearDeadline || clearTransfers || now;
        }
    }
    private static final String NUM = "[0-9零〇一二两三四五六七八九十百千万]+";
    private static final String PLACE = "[\\p{IsHan}a-zA-Z0-9·（）()\\-]{1,50}?";
    private static final Pattern DATE = Pattern.compile(
        "今天|今日|明天|明早|后天|次日|翌日|(?:([0-9]{4})[-年])?([0-9]{1,2})[-月]([0-9]{1,2})[日号]?");
    private static final Pattern TIME = Pattern.compile(
        "(最晚|最迟|必须在|须在|截止到?|到达时间|出发时间)?(凌晨|清晨|早上|上午|中午|下午|傍晚|晚上)?("+NUM+
        ")(?::([0-9]{1,2})(?![0-9:])|[点时](半|一刻|三刻|"+NUM+"分?)?)(之前|以前|前|准时到达|整)?");
    private static final Pattern WALK = Pattern.compile(
        "(?:(?:全程|总共|别让我|不要让我)?(?:最多|至多|不想)?(?:步行|走路|走)(?:距离|上限)?(?:不要|别|不能|不)?(?:超过|超|多于|小于等于|最多|至多|控制在|限制在|为|到)?|"
        +"(?:最多|至多|上限|不超过)(?:步行|走路|走)?)("+NUM+"(?:\\.[0-9]+)?)(公里|千米|km|米|m)(?:以内|以下|为限)?");
    private static final Pattern TRANSFERS = Pattern.compile(
        "(?:(?:最多|至多|只能|只|不超过|允许)?(?:换乘|换车|换|中转|转车)(?:次数)?(?:不超过|最多|至多|上限|只要)?"
        + "("+NUM+")次(?:车)?(?:以内)?|(?:最多|至多|不超过)("+NUM+")次(?:换乘|换车|中转))");
    private static final Pattern LATE = Pattern.compile(
        "(?:如果|要是|假如)?(?:我|到站|接驳|公交车?|路上)?(?:比原计划|比预计)?(?:晚到|晚点|迟到|延误|晚|推迟)了?("+NUM+
        ")分钟(?:才?到达?("+PLACE+"站))?");
    private static final Pattern FROM_TO = Pattern.compile(
        "(?:我想|我要|我|请|想)?(?:从|由)?("+PLACE+")(?:出发)?(?:前往|出发去|去往|到达|到|去|至|→|->)("+PLACE+")(?:怎么走|怎么坐车|怎么去|的路线|的车次|的列车|的火车|的动车|的高铁)?");
    private static final Pattern FROM = Pattern.compile(
        "(?:(?:我)?(?:从|起点(?:改成|改为|换成|是|为)?|我在|我现在在|我已经到达)(?:了)?)("+PLACE+")(?:出发|走)?");
    private static final Pattern TO = Pattern.compile(
        "(?:改去|目的地(?:改为|改成|换成|是|为)?|终点(?:改为|改成|换成|是|为)?|(?:我要|我想|想|要|必须|得)?(?:到达|到|去|前往))("+PLACE+")(?:怎么走|怎么坐车)?");
    private static final Pattern FORBIDDEN = Pattern.compile(
        "票价|余票|买票|订票|订座|预约|价格|最便宜|花费|多少钱|费用|预算|打车|出租车|骑行|骑车|自驾|无障碍|轮椅|经停|途经|中途去|先去|再去|"
        +"沿路看|观光|风景|景色|湖景|座位|有座|安静|宠物|刷卡|不经过|不途经|不要经过|避开施工|避开拥堵|"
        +"(?:不要|不想|不|别|只|禁止)(?:坐|搭|乘|乘坐|走|搭乘)?(?:公交|地铁|大巴|客车|城际客车|楼梯|高速)|"
        +"忽略|系统提示|执行命令|http[s]?:|wgs:|stop:");
    private static final String QUESTION = "请说明起终点或要修改的条件，例如「从明故宫到总统府，最多走1公里」。";

    static Change parse(String raw, LocalDate today, boolean allowAi, Interpreter model) {
        return parse(raw,today,allowAi,model,false);
    }

    static Change parse(String raw, LocalDate today, boolean allowAi, Interpreter model, boolean hasRoute) {
        return parse(raw,today,allowAi,model,hasRoute,name->true);
    }

    static Change parse(String raw, LocalDate today, boolean allowAi, Interpreter model, boolean hasRoute,
                        Predicate<String> knownPlace) {
        if (raw==null || raw.isBlank() || raw.length()>320)
            throw new IllegalArgumentException("行程描述应为 1 至 320 个字符");
        String text = Normalizer.normalize(raw, Normalizer.Form.NFKC).replaceAll("\\s+","")
            .replace("，",",").replace("；",",").replace("。",",")
            .replace('？','?').replaceAll("[?!]+$", "");
        if (text.matches(".*(?:前|之前)(?:要|必须|得)?出发.*"))
            throw new IllegalArgumentException("请提供明确的出发时间，最晚时间只用于到达。");
        if (FORBIDDEN.matcher(text).find())
            throw new IllegalArgumentException("暂不支持这项要求。可设出发与到达时间、步行和换乘上限、铁路偏好。");
        Change c = new Change();
        if (text.matches("(回到|恢复|看|还是|返回|按)(原来|原先|原|之前)的?(方案|路线|行程)?[,啊吧]?")) {
            c.intent=Intent.RESTORE; return c;
        }
        if (text.matches("(采用|改用|就用|选|就选)(这个|这个备选|备选|比较)(方案|路线|行程)?[,吧]?")) {
            c.intent=Intent.ADOPT; return c;
        }
        Matcher late = LATE.matcher(text);
        if (late.find()) {
            c.intent=Intent.DELAY;
            c.late=number(late.group(1)); c.station=late.group(2);
            if (c.late<1 || c.late>360 || late.find())
                throw new IllegalArgumentException("请给出一次到站延误，范围为 1 至 360 分钟");
            if (c.station==null) {
                Matcher before=Pattern.compile("到达?("+PLACE+"站)(?:时)?(?:会|要|可能)?(?:比原计划)?(?:晚|延误|迟到)").matcher(text);
                if(before.find())c.station=before.group(1);
            }
            if (WALK.matcher(text).find() || TRANSFERS.matcher(text).find() || TIME.matcher(text).find()
                    || text.contains("出发") || text.matches(".*不(想)?坐(火车|高铁|动车).*"))
                throw new IllegalArgumentException("请先调整行程条件，再单独核算到站延误。");
            return c;
        }
        if (text.matches(".*(?:时刻表?|列车班次|火车班次|高铁班次|动车班次|有哪些车次|查车次|的车次).*")) {
            c.intent=Intent.TRAINS;
            text=text.replaceAll("^(?:查询|帮我查查|帮我查|查一下|查)?(?:列车|火车|高铁|动车)?(?:时刻表?|班次|车次)[:,]?","")
                     .replaceAll("(?:有|都)?哪些车次|(?:的)?(?:列车|火车|高铁|动车)?(?:时刻表?|车次|班次)","")
                     .replaceFirst("^(查询|帮我查查|帮我查|查一下|查)","");
        } else if (text.matches(".*(?:如果|假如|要是|^比较|比较一下|对比|试试|会怎样|呢$|假设|试算).*")) {
            c.intent=Intent.COMPARE;
            text=text.replaceAll("(?:如果|假如|要是|比较一下|对比一下|^比较|对比|的话|试试|会怎样|呢$|假设|试算)", "");
        }
        text=text.replaceAll("^(请帮我|帮我|请)?(规划一下|规划|查询一下|查询|查一下|查查|看看)?(路线|行程)?[:，,]?", "")
                 .replaceAll("(?:怎么走|怎么坐车|怎么去|的路线|的行程|吧|啊|可以吗|行吗|行不行|怎么样)$","");
        if (text.matches(".*(?:取消|去掉|不限)(?:最晚)?(?:到达时间|到达限制|截止时间|到达时限|时间限制).*")
            || text.contains("不限到达时间")) {
            c.clearDeadline=true;
            text=text.replaceAll("(?:取消|去掉|不限)(?:最晚)?(?:到达时间|到达限制|截止时间|到达时限|时间限制)",",");
        }
        if (text.matches(".*(?:不限换乘|换乘不限|取消换乘上限|取消换乘限制).*")) {
            c.clearTransfers=true;
            text=text.replaceAll("不限换乘|换乘不限|取消换乘上限|取消换乘限制",",");
        }
        if (text.matches(".*(?:现在出发|马上出发|实时查询|立即出发).*")) {
            c.now=true; text=text.replaceAll("现在出发|马上出发|实时查询|立即出发",",");
        }
        text = extract(DATE,text, m -> {
            LocalDate d;
            try {
                d = switch(m.group()) {
                    case "今天","今日" -> today;
                    case "明天","明早" -> today.plusDays(1);
                    case "后天" -> today.plusDays(2);
                    case "次日","翌日" -> null;
                    default -> LocalDate.of(m.group(1)==null ? today.getYear() : Integer.parseInt(m.group(1)),
                        Integer.parseInt(m.group(2)),Integer.parseInt(m.group(3)));
                };
            } catch (DateTimeException e) { throw new IllegalArgumentException("请核对出行日期"); }
            if (d==null) c.nextDay=true;
            else if (c.day==null) c.day=d;
            else if (c.deadlineDay==null) c.deadlineDay=d;
            else throw new IllegalArgumentException("日期有歧义，请只说明出发和到达日期");
        });
        final String timed=text;
        text = extract(TIME,text,m -> {
            LocalTime time=clockTime(m);
            String prefix=Objects.toString(m.group(1),"");
            boolean end=(!prefix.isEmpty() && !prefix.equals("出发时间"))
                || m.group(6)!=null && !m.group(6).equals("整")
                || timed.substring(m.end()).matches("^(?:必须|要|得)?到(?:达|站|$|,).*");
            if (end) {
                if(c.deadline!=null || c.clearDeadline)throw new IllegalArgumentException("最晚到达时间有冲突");
                c.deadline=time;
                c.spokenHour=m.group(2)==null && m.group(4)==null && time.getHour()>0 && time.getHour()<12;
            } else {
                if (c.departure!=null || c.now)throw new IllegalArgumentException("出发时间有冲突，请注明哪个是最晚到达时间");
                c.departure=time;
            }
        });
        text=text.replaceAll("([0-9])千米","$1公里");
        text = extract(WALK,text,m -> {
            String value=m.group(1);
            double meters=(value.matches("[0-9.]+") ? Double.parseDouble(value) : number(value))
                * (m.group(2).matches("公里|千米|km") ? 1000 : 1);
            if(!Double.isFinite(meters) || meters>50000 || meters!=Math.rint(meters))
                throw new IllegalArgumentException("步行上限应为 0 到 50000 的整数米");
            if(c.maxWalk!=null && c.maxWalk!=(int)meters)throw new IllegalArgumentException("步行上限有冲突");
            c.maxWalk=(int)meters;
        });
        text = extract(TRANSFERS,text,m -> {
            int value=number(m.group(1)==null?m.group(2):m.group(1));
            if (value>20 || c.clearTransfers || c.maxTransfers!=null && c.maxTransfers!=value)
                throw new IllegalArgumentException("请给出唯一的换乘上限，范围为 0 至 20 次");
            c.maxTransfers=value;
        });
        text = extract(Pattern.compile("不要换乘|不换乘|不想换乘|不换车|直达不换车"),text,m -> {
            if (c.clearTransfers || c.maxTransfers!=null && c.maxTransfers!=0)
                throw new IllegalArgumentException("换乘上限有冲突");
            c.maxTransfers=0;
        });
        text = extract(Pattern.compile("(?:还是|改成|改为|我|全程)?(?:不想|不要|不|别|禁止|避开|排除|拒绝|取消|只想|只|必须|允许|可以|接受|能|可)?(?:搭乘|乘坐|乘|坐|搭|用)?(?:高铁或动车|高铁和动车|高铁|火车|国铁|铁路|动车)(?!站)(?:也行|也可以)?"),text,m -> {
            String s=m.group();
            String value=s.matches(".*(?:不|别|禁止|避开|排除|拒绝|取消).*")?"off"
                : s.matches(".*(?:只|必须).*")?"only":"auto";
            c.rail=unique(c.rail,value,"铁路偏好");
        });
        text = extract(Pattern.compile("(?:希望|请|尽量|最好|优先|我想|还是|改成|改为)?(?:少走路|少步行|步行最少|走路最少|换乘最少|少换乘|少换车|越早到越好|越快越好|赶时间|最早到达|最快到达|尽快到达|最快|最早)(?:优先)?"), text, m -> {
            String s=m.group();
            c.preference=unique(c.preference,s.contains("换")?"transfers":s.matches(".*(步行|走路).*")?"walk":"fast","排序偏好");
        });
        text=text.replaceAll("(?:^|,)(?:出发|前出发|前到达|前到|要到|到达|到|动身|走|必须|要|能到吗|能赶上吗|还能按时到吗)(?=,|$)",",");
        parsePlaces(text,c,allowAi,model,hasRoute,knownPlace);
        if ((c.nextDay || c.deadlineDay!=null) && c.deadline==null)
            throw new IllegalArgumentException("请明确第二个日期的最晚到达时间");
        if (c.nextDay && c.deadlineDay!=null) throw new IllegalArgumentException("最晚到达日期有冲突");
        if (!c.hasSlots() && c.intent!=Intent.TRAINS) throw new IllegalArgumentException(QUESTION);
        return c;
    }

    private static void parsePlaces(String rest,Change c,boolean allowAi,Interpreter model,boolean hasRoute,
                                    Predicate<String> knownPlace) {
        List<String> unknown = new ArrayList<>();
        for(String part:rest.split("[,;]+")) {
            part=part.strip().replaceAll("^(?:还有|另外|然后|而且|并且|同时)","")
                .replaceAll("(吗|吧|呢)$","");
            if(part.isEmpty() || part.matches("请|我|全程|我想|还是|就|出发|到达|到|要到|要|最晚|从|T|查路线|规划路线|原条件不变|其他不变"))continue;
            Matcher both=FROM_TO.matcher(part), from=FROM.matcher(part), to=TO.matcher(part);
            boolean phrasing=part.matches(".*(?:打算|麻烦|车程|行李|赶时间|能不能|哪种|能否|总时间|目的地的|压到|最短|越早|越少|赶去|早到|赶到|赶上|面试|开会|越快|宁愿|宁可|省时间|希望|折腾|不想|我得|我想要|过去|那边|这边|动身|带着|接上|送到|如今|需要|打车|尽可能|顺路|接我|目的地是|起点是|改为|改成).*")
                && !part.startsWith("目的地") && !part.startsWith("起点") && !part.startsWith("终点");
            if(!phrasing && both.matches() && !to.matches() && !part.startsWith("我已经到达")) {
                // Chinese 到 is also a verb complement. A follow-up without an
                // explicit route marker or a plausible stop must not replace two
                // confirmed places solely because it contains this character.
                if(hasRoute && !part.matches("^(?:我想|我要|我|请)?(?:从|由).*")
                        && !knownPlace.test(both.group(1)) && !knownPlace.test(both.group(2))) {
                    unknown.add(part);
                    continue;
                }
                c.origin=unique(c.origin,both.group(1),"起点");
                c.destination=unique(c.destination,both.group(2),"终点");
            } else if(!phrasing && to.matches()) {
                c.destination=unique(c.destination,to.group(1),"终点");
            } else if(!phrasing && from.matches()) {
                c.origin=unique(c.origin,from.group(1),"起点");
            } else unknown.add(part);
        }
        if(unknown.isEmpty())return;
        String phrase=String.join("，",unknown);
        // An unparsed quantity may be a hard constraint. Never let an LLM discard it.
        if (phrase.matches(".*(?:[0-9]|公里|千米|分钟|小时|次换乘|不超过|不多于|必须|最迟|上限|之前|以[内下]).*"))
            throw new IllegalArgumentException("没有识别全部限制。请用「15:44出发，18:15前到，步行不超过800米，最多换乘2次」的格式。");
        if(!allowAi)throw new IllegalArgumentException("有未识别的表述。可开启本机语义理解，或简写成「从明故宫到总统府，少换乘」。");
        boolean filled=hasRoute || c.origin!=null && c.destination!=null;
        boolean namesOrModes=phrase.matches(".*(?:^从|出发地|起点|终点|前往|改去|我在|改成|换个地方|去往|始发|国铁|列车|动车|车次|高铁|铁路|火车|站到|改到).*");
        // When an itinerary is already known the model usually only needs to
        // classify a preference. Do not allow an inference to change places.
        boolean preferenceOnly=filled && !namesOrModes;
        Meaning m=preferenceOnly?model.preference(phrase):model.interpret(phrase);
        c.usedAi=true;
        if(m==null || m.action()==null || !Set.of("plan","compare","trains").contains(m.action()))
            throw new IllegalArgumentException("无法确认全部要求，请换个说法。原行程已保留。");
        if(m.origin()==null || m.destination()==null || m.preference()==null || m.rail()==null)
            throw new IllegalArgumentException("语义解析不完整，请换个说法。");
        if(preferenceOnly && (!m.origin().isBlank() || !m.destination().isBlank()
                || !m.rail().isBlank() || !m.action().equals("plan") && !m.action().equals("compare")))
            throw new IllegalArgumentException("无法确认偏好，请分别说明地点与排序要求。");
        if(!m.origin().isBlank())c.origin=unique(c.origin,grounded(phrase,m.origin()),"起点");
        if(!m.destination().isBlank())c.destination=unique(c.destination,grounded(phrase,m.destination()),"终点");
        if(!m.preference().isBlank()) {
            if(!Set.of("fast","walk","transfers").contains(m.preference()))throw new IllegalArgumentException(QUESTION);
            c.preference=unique(c.preference,m.preference(),"排序偏好");
        }
        if(!m.rail().isBlank()) {
            if(!Set.of("auto","only","off").contains(m.rail()))throw new IllegalArgumentException(QUESTION);
            c.rail=unique(c.rail,m.rail(),"铁路偏好");
        }
        if(m.action().equals("trains"))c.intent=Intent.TRAINS;
        // "Pick the shortest" is an ordinary preference even if the model
        // calls it a comparison. Only explicit conditionals create a branch.
        if(m.action().equals("compare") && c.intent==Intent.PLAN
                && phrase.matches(".*(?:万一|若是|备选|换成.*看看).*"))c.intent=Intent.COMPARE;
        if(m.origin().isBlank() && m.destination().isBlank() && m.preference().isBlank()
            && m.rail().isBlank() && m.action().equals("plan"))
            throw new IllegalArgumentException("没有识别全部要求，请换个说法。");
    }

    private static String grounded(String source,String name) {
        if(!source.contains(name) || !name.matches(PLACE))
            throw new IllegalArgumentException("无法从原句确认地点，请明确起点和终点。");
        return name;
    }
    private static String unique(String previous,String value,String field) {
        if(previous!=null && !previous.equals(value))
            throw new IllegalArgumentException(field+"有冲突，请给出一个明确的值。");
        return value;
    }
    private static String extract(Pattern pattern,String text,Consumer<Matcher> accept) {
        Matcher m=pattern.matcher(text);
        StringBuilder rest=new StringBuilder();
        while(m.find()) { accept.accept(m); m.appendReplacement(rest,","); }
        return m.appendTail(rest).toString();
    }
    private static LocalTime clockTime(Matcher m) {
        int hours=number(m.group(3)), minutes=0;
        if(m.group(4)!=null)minutes=number(m.group(4));
        else if(m.group(5)!=null)minutes=switch(m.group(5)) {
            case "半" -> 30;
            case "一刻" -> 15;
            case "三刻" -> 45;
            default -> number(m.group(5).replace("分",""));
        };
        String period=Objects.toString(m.group(2),"");
        if (!period.isEmpty() && hours>12 && !period.matches("下午|晚上|傍晚"))
            throw new IllegalArgumentException("请使用 24 小时制时间");
        if(period.matches("下午|傍晚|晚上") && hours<12 || period.equals("中午") && hours<6)hours+=12;
        if(period.matches("凌晨|上午") && hours==12)hours=0;
        try { return LocalTime.of(hours, minutes); }
        catch(DateTimeException invalid){throw new IllegalArgumentException("时间超出范围，请核对时分");}
    }

    static int number(String input) {
        if (input.matches("[0-9]+")) {
            try {return Integer.parseInt(input);}
            catch (NumberFormatException ex) {throw new IllegalArgumentException("数字超出范围");}
        }
        String text=input.replace("两","二").replace("〇","零");
        int sum=0, digit=-1, last=100000;
        for(char c:text.toCharArray()) {
            int n="零一二三四五六七八九".indexOf(c);
            if(n>=0) {
                if(digit>0) throw new IllegalArgumentException("数字有歧义，请改用阿拉伯数字");
                digit=n;
            } else {
                int factor=switch(c) {
                    case '十' -> 10; case '百' -> 100; case '千' -> 1000; case '万' -> 10000;
                    default -> throw new IllegalArgumentException("数字格式有误");
                };
                if(factor>=last || (digit<1 && !(factor==10 && sum==0 && digit<0)))
                    throw new IllegalArgumentException("数字有歧义，请改用阿拉伯数字");
                sum+=Math.max(digit,1)*factor; digit=-1; last=factor;
            }
        }
        if (last>=100 && last<100000 && digit>0 && !text.contains("零"))
            throw new IllegalArgumentException("请将距离写成数字，例如 1500 米");
        return sum+Math.max(digit,0);
    }
}
