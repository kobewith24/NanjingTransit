package cn.njtransit;

import com.fasterxml.jackson.databind.JsonNode;
import java.text.Normalizer;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** Parse into a field-level, evidence-backed draft. This class never writes an itinerary. */
@Service
final class DocumentImport {
    record Request(String kind,String text,boolean useAi,boolean archive,LocalDate referenceDate,
                   TravelPlan.Visit previous,boolean forceAi) {
        Request(String kind,String text,boolean useAi,boolean archive,LocalDate referenceDate,TravelPlan.Visit previous) {
            this(kind,text,useAi,archive,referenceDate,previous,false);
        }
    }
    record Value(String value,String evidence,String source) {}
    record Draft(String kind,Map<String,Value> fields,List<String> warnings,boolean usedAi,String sourceRef) {}
    private static final String NUM="[0-9零〇一二两三四五六七八九十百]+";
    private static final String SPAN="(?:半(?:个)?小时|"+NUM+"(?:个)?(?:小时|分钟|分|刻钟))";
    private static final Pattern DATE=Pattern.compile(
            "(?<![0-9])(?<![0-9]:)(?:(20\\d\\d)[年./-])?(\\d{1,2})[月./-](\\d{1,2})(?:日|号)?(?![0-9])|今天|明天|后天|今日|明日|(?:本|这|下|下下)?(?:周|星期)[一二三四五六日天]");
    private static final Pattern TIME=Pattern.compile(
            "(凌晨|清晨|上午|早上|中午|下午|晚上|傍晚)?(?:([0-9]{1,2}):([0-9]{2})(?![0-9])|("+NUM+")[点时](?!间|长|候|需)(半|一刻|三刻|"+NUM+"分?)?)");
    private static final Pattern TRAIN=Pattern.compile("(?<![a-zA-Z])([GCDTK]\\d{1,5})(?![0-9:])",Pattern.CASE_INSENSITIVE);
    private static final Pattern RAIL_STATION=Pattern.compile(RailStation.ALL.values().stream()
            .map(RailStation::name).distinct().sorted(Comparator.comparingInt(String::length).reversed())
            .map(Pattern::quote).collect(Collectors.joining("|","(?:",")(?:站)?")));
    private static final Pattern SHIFT=Pattern.compile("(提前|早到|提早|推迟|延后|延期|顺延|往后推|往前挪|延迟|后移|前移)(?:了)?("+SPAN+")");
    private static final Pattern LEAD_EDIT=Pattern.compile(
            "(?:签到|报到|入场|检录|到场)(?:要求|时限|时间|提前量)?(?:由|从|原为)"+
            "(?:提前|提早)?"+SPAN+"(?:现)?(?:改为|调整为|改成|变更为|变为|延长到|缩短到)(?:提前|提早)?("+SPAN+")");
    private static final Pattern LENGTH=Pattern.compile("(?:时长(?:调整为|改为|变更为)?|预计持续|预计用时|持续|历时|用时|耗时|共需|约需|预计耗时|全程|面谈大约|面试时间约|时长约|预计)[:为约]*("+SPAN+")");
    private static final Pattern EVENT=Pattern.compile("面试|复试|笔试|宣讲会|答辩|会议|报到|培训|讲座|考试|演出|面谈|见面|开会|活动");
    private static final Pattern SITE=Pattern.compile(
            "(?:地点|地址|会场|位置|目的地|面试地|集合点|报到点)(?:由[^,，。;；\\n]{1,30}?(?=改为|改成|调整到|变更为))?"
            +"(?:已|现)?(?:调整至|调整到|改至|改到|改为|改成|换成|换到|变更为|变更到|定在|设在|为|是|在|[:])?[:]?([^,，。;；!！?？\\n]{1,65})");
    private static final Pattern DESTINATION=Pattern.compile(
            "(?:抵达|到达|赶到|前往|(?<!早)到(?!时|场|达时间)|(?<!现)在(?:了)?|(?<![定将])于(?=[^0-9今明后]))([^,，。;；!！?？\\n]{2,45}?)(?=签到|集合|碰头|参加|报到|面试|开会|举行|办理|进行|附近|[,，。;；!！?？\\n]|$)");
    private static final Pattern PII=Pattern.compile(
            "(?i)(?:[0-9]{17}[0-9X]|1[3-9][0-9]{9}|[A-Z][0-9A-Z]{9,}|(?:订单号|证件号|手机号|身份证号|乘车人|旅客姓名|联系人|电话|邮箱|座位号)[:]?[^,;。\\n]{1,32}|[\\w.+-]+@[a-z0-9.-]+)");
    private static final DateTimeFormatter MINUTE=DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    private final TicketResolver resolver;
    private final LocalTripInterpreter model;
    DocumentImport(TicketResolver resolver,LocalTripInterpreter model) {
        this.resolver=resolver;this.model=model;
    }

    static String clean(String message) {
        if(message==null || message.isBlank() || message.length()>4000)
            throw new IllegalArgumentException("请粘贴 1 至 4000 字的单张车票或一条通知。");
        String normalized=Normalizer.normalize(message,Normalizer.Form.NFKC)
                .replaceAll("(?<=\\d)[ \\t]+(?=\\d{1,2}:)",",").replaceAll("[\\t \\u00a0\\u200b]+","")
                .replace('；',';').replace('，',',').replaceAll("\\r\\n?","\n");
        return PII.matcher(normalized).replaceAll("【已省略】");
    }

    Draft read(Request request) {
        if(request==null || request.kind()==null || !Set.of("ticket","notice","change").contains(request.kind()))
            throw new IllegalArgumentException("请选择车票、通知或变更。");
        String text=clean(request.text());
        String sourceRef=ItineraryStore.digest(request.kind+"\n"+text);
        boolean change=request.kind.equals("change");
        if(change && (request.previous==null || request.previous.at()==null))
            throw new IllegalArgumentException("请先选定要修改的活动并填写原时间。");
        if(change && sourceRef.equals(request.previous.sourceRef()))
            return new Draft(request.kind,Map.of(),List.of("该活动已应用相同变更，未重复调整。"),false,sourceRef);
        LocalDate today=LocalDateTime.ofInstant(resolver.asOf(request.archive),Planner.ZONE).toLocalDate();
        LocalDate reference=change?request.previous.at().toLocalDate():
                request.referenceDate==null?today:request.referenceDate;
        Map<String,Value> fields=new LinkedHashMap<>();
        List<String> warnings=new ArrayList<>();
        if(text.contains("【已省略】"))warnings.add("已过滤部分个人信息，请检查剩余字段。");
        if(request.kind.equals("ticket")) {
            ticket(text,today,reference,fields,warnings);
            return new Draft(request.kind,fields,warnings,false,sourceRef);
        }
        var prior=change?request.previous:null;
        var notes=new ArrayList<String>();
        notice(text,today,reference,prior,null,fields,notes);
        boolean usedAi=false;
        if(request.useAi && (request.forceAi || uncertain(text,fields,change))) {
            if(model.enabled() && text.length()<=1800) {
                try {
                    JsonNode selected=model.readNotice(text,change);
                    Map<String,Value> interpreted=new LinkedHashMap<>();
                    var assistedNotes=new ArrayList<String>();
                    notice(text,today,reference,prior,selected,interpreted,assistedNotes);
                    fields=interpreted; notes=assistedNotes; usedAi=true;
                } catch(IllegalStateException unavailable) {
                    warnings.add("本机模型繁忙或未返回有效结果，已用规则识别。");
                }
            } else warnings.add("未启用模型或通知太长，已用规则识别。");
        }
        warnings.addAll(notes);
        if(fields.isEmpty())warnings.add("没有可靠识别出可用字段，请手动填写。");
        return new Draft(request.kind,fields,warnings,usedAi,sourceRef);
    }

    // Explicit fields have deterministic meaning. Ask the local model only
    // when a phrase is unresolved or two active times may have different roles.
    private static boolean uncertain(String text,Map<String,Value> fields,boolean change) {
        if(fields.isEmpty())return true;
        if(!change && (!fields.containsKey("at") || !fields.containsKey("place")))return true;
        if(change && !fields.containsKey("place") && text.matches("(?s).*(改在|换到|改去|挪到|碰头|集合点|新地址).*"))return true;
        if(!fields.containsKey("at") && TIME.matcher(text).find())return true;
        if(!fields.containsKey("duration") && text.matches("(?s).*(预计|时长|持续|结束|全程).*"))return true;
        if(!fields.containsKey("advance") && text.matches("(?s).*(提前到|提早到|先到场|检录截止).*"))return true;
        return DATE.matcher(text).results().limit(2).count()>1
            || TIME.matcher(text).results().limit(2).count()>1
            || text.matches("(?s).*(以.+为准|原计划|原定|另行|临时调整|更新如下|最新安排|原地点).*");
    }

    private static String literal(JsonNode model, String field,String original) {
        if(model==null || !model.path(field).isTextual())return "";
        String s=model.path(field).asText().strip();
        if(s.length()<2 || s.length()>80 || s.contains("【已省略】") || !original.contains(s))return "";
        return s;
    }

    private static void put(Map<String,Value> values,String key,String value,String evidence,boolean ai) {
        values.put(key,new Value(value,evidence,ai?"model":"rule"));
    }

    private record Part<T>(String raw,T value,int start,int end) {}
    private static <T> List<Part<T>> parts(Pattern regex,String text,Function<Matcher,T> converter) {
        var m=regex.matcher(text); List<Part<T>> matches=new ArrayList<>();
        while(m.find()) {
            try {
                T value=converter.apply(m);
                if(value!=null)matches.add(new Part<>(m.group(),value,m.start(),m.end()));
            } catch(IllegalArgumentException | DateTimeException ex) {
                throw new IllegalArgumentException("无法确认「"+m.group()+"」，请核对日期、时间或数字格式。");
            }
        }
        return matches;
    }

    static LocalDate date(Matcher m,LocalDate today,LocalDate reference) {
        if(m.group(2)==null && (m.group().contains("周") || m.group().contains("星期"))) {
            String weekday=m.group();
            int delta=weekday.startsWith("下下")?14:weekday.startsWith("下")?7:0;
            int day="一二三四五六日".indexOf(weekday.replace("天","日").charAt(weekday.length()-1))+1;
            var target=today.plusDays(day-today.getDayOfWeek().getValue()+delta);
            if((weekday.startsWith("周") || weekday.startsWith("星期")) && target.isBefore(today))target=target.plusWeeks(1);
            return target;
        }
        if(m.group(2)==null)return switch(m.group()) {
            case "明天","明日" -> today.plusDays(1);
            case "后天" -> today.plusDays(2);
            default -> today;
        };
        int month=Integer.parseInt(m.group(2)),day=Integer.parseInt(m.group(3));
        int year=m.group(1)==null?reference.getYear():Integer.parseInt(m.group(1));
        if(m.group(1)==null && reference.getMonthValue()==12 && month==1)year++;
        return LocalDate.of(year,month,day);
    }

    private static LocalTime time(Matcher m) {
        int h=TripLanguage.number(m.group(2)==null?m.group(4):m.group(2));
        String minutes=m.group(2)==null?Objects.toString(m.group(5),"0"):m.group(3);
        int min=switch(minutes) {
            case "半" -> 30;
            case "一刻" -> 15;
            case "三刻" -> 45;
            default -> TripLanguage.number(minutes.replace("分",""));
        };
        String period=Objects.toString(m.group(1),"");
        if(period.matches("下午|晚上|傍晚") && h<12 || period.equals("中午") && h<6)h+=12;
        if(period.equals("凌晨") && h==12)h=0;
        return LocalTime.of(h,min);
    }

    private static int duration(String raw) {
        if(raw.startsWith("半"))return 30;
        int n=TripLanguage.number(raw.replaceAll("(个)?(小时|分钟|分|刻钟)$",""));
        if(n>1440)throw new IllegalArgumentException("时间跨度过大，请核对。");
        return Math.multiplyExact(n,raw.endsWith("小时")?60:raw.endsWith("刻钟")?15:1);
    }

    private static void ticket(String text,LocalDate today,LocalDate reference,Map<String,Value> out,List<String> warnings) {
        if(text.matches("(?s).*(退票成功|已退票|订单已取消|已取消订单|已作废|车次停运|已停运|取消乘车).*"))
            throw new IllegalArgumentException("这条消息包含取消、退票或停运提示。请核对有效车票。");
        var numbers=parts(TRAIN,text,m->m.group(1).toUpperCase(Locale.ROOT));
        if(numbers.stream().map(Part::value).distinct().count()>1)
            throw new IllegalArgumentException("检测到多个车次，请每次仅导入一张有效车票。");
        if(!numbers.isEmpty())put(out,"number",numbers.getFirst().value,numbers.getFirst().raw,false);
        else warnings.add("没有识别到车次，请核对票面字母和数字。");

        var stations=parts(RAIL_STATION,text,m->TravelPlan.station(m.group()).label());
        List<String> known=stations.stream().map(Part::value).distinct().toList();
        if(known.size()==2) {
            for(int i=0;i<2;i++) {
                String name=known.get(i);
                var part=stations.stream().filter(s->s.value.equals(name)).findFirst().orElseThrow();
                put(out,i==0?"from":"to",name,part.raw,false);
            }
            if(stations.stream().anyMatch(s->!s.raw.endsWith("站")))
                warnings.add("原文存在未带“站”的地名，请确认具体车站，注意南京站和南京南站的区别。");
        } else warnings.add("未能唯一确定上、下车站，请手动选择实际车站。");

        var dates=parts(DATE,text,m->date(m,today,reference));
        var times=parts(TIME,text,DocumentImport::time);
        if(!dates.isEmpty()) {
            var d=dates.getFirst();
            put(out,"date",d.value.toString(),d.raw,false);
            if(!d.raw.matches("20\\d{2}.*"))warnings.add("日期未写全年份，请核对推定的乘车日期。");
        } else warnings.add("缺少乘车日期，请填写乘车日。");
        if(times.size()>2) {
            warnings.add("出现多个时刻，已留空。请核对发车和到达时间，避免误用出票时间。");
            return;
        }
        if(!times.isEmpty()) {
            var t=times.getFirst();
            boolean loneArrival=times.size()==1 && (before(text,t.start).matches(".*(到达|抵达|到站)(时间|时刻)?[:]?")
                    || after(text,t.end).matches("^(到达|抵达|到站).*"));
            if(!loneArrival)put(out,"departure",t.value.toString(),t.raw,false);
            if((loneArrival || times.size()==2) && !dates.isEmpty()) {
                var end=times.getLast();
                LocalDate day=dates.getFirst().value;
                if(dates.size()==2)day=dates.getLast().value;
                else if(text.contains("次日") || text.contains("翌日") || text.contains("+1天") ||
                    !loneArrival && end.value.isBefore(t.value))day=day.plusDays(1);
                put(out,"arrival",day.atTime(end.value).format(MINUTE),end.raw,false);
                if(!day.equals(dates.getFirst().value))warnings.add("识别为跨日到达，请确认到达日期。");
            }
        }
        if(!out.containsKey("arrival"))warnings.add("未填写到达时间时，将按乘车日和站对查询该车次。");
    }

    private static String before(String text,int i) {
        return text.substring(Math.max(0,i-14),i).replace("\n"," ");
    }
    private static String after(String text,int i) {
        return text.substring(i,Math.min(i+14,text.length())).replace("\n"," ");
    }
    private static boolean publication(String text,int start) {
        String prefix=text.substring(Math.max(0,start-36),start);
        return prefix.matches("(?s).*(?:发布时间|发布于|发送时间|发送于|发信时间|接收时间|发件日期|打印时间)[:为]?[^,;。\\n]*,?");
    }
    private static boolean replacement(String text,int when) {
        return before(text,when).matches(".*(?:改为|改到|改至|调整到|调整为|变更为|延至|推迟至|更正为|现定于|现为|提前至)[^,。;]{0,12}$");
    }

    private static <T> Part<T> select(List<Part<T>> choices,String hint,String source,boolean isChange) {
        if(choices.isEmpty())return null;
        var revised=choices.stream().filter(p->replacement(source,p.start)).toList();
        if(revised.size()==1)return revised.getFirst();
        if(!hint.isEmpty()) {
            var matched=choices.stream().filter(t->hint.contains(t.raw) || t.raw.contains(hint)).toList();
            if(matched.size()==1 && !(isChange && before(source,matched.getFirst().start).matches(".*原定[^,。;]*")))
                return matched.getFirst();
        }
        if(choices.size()==1 && !(isChange && before(source,choices.getFirst().start).matches(".*原定[^,。;]*")))
            return choices.getFirst();
        return null;
    }

    private static String cleanPlace(String name) {
        return name.replaceFirst("^(?:改为|改成|改到|调整至|调整为|变更为|由|为|至|在|到|[:：])+","")
                .replaceFirst("(?:附近的办公地点|附近的办公室|附近|这边|门口集合|进行面试|参加面试|签到|集合|报到|参加会议|进行考试|开会|参加活动|参加考试|请准时出席|[。,.；;。】])+$","")
                .strip();
    }
    private static String recognizedSite(String text) {
        var m=SITE.matcher(text);String match="";
        while(m.find()) {
            String place=cleanPlace(m.group(1));
            if(place.matches(".*(?:不变|照旧|原址|原地|另行通知|待定|保持|不调整|未变|[0-9]点).*"))continue;
            if(!place.isEmpty())match=place;
        }
        if(!match.isEmpty())return match;
        var a=DESTINATION.matcher(text);
        while(a.find()) {
            String place=cleanPlace(a.group(1));
            // A leading 在 can introduce a date followed by the actual destination.
            if(place.matches(".*(?:月|:|点|日).*?(?:抵达|到达|到).+"))
                place=place.replaceFirst("^.*(?:抵达|到达|到)","");
            // Normalize a second location preposition after a date or an introductory clause.
            if(place.matches(".*(?:月|:|点|日|安排).*?(?:在|于).+"))
                place=place.replaceFirst("^.*(?:在|于)(?:了)?","");
            if(place.matches(".*(?:[0-9]:|月[0-9]|时刻|不变|办公室地点|规定时间|签到时间|提前|早到|分钟|一刻钟|小时|[一二三四五六七八九十]点|【|通知).*"))continue;
            if(place.length()>=2 && !place.equals("会场") && !place.contains("大家"))match=place;
        }
        return match;
    }

    private static void notice(String text,LocalDate today,LocalDate reference,TravelPlan.Visit original,
                               JsonNode hints,Map<String,Value> out,List<String> warnings) {
        boolean change=original!=null;
        if(text.matches("(?s).*(取消面试|活动取消|面试取消|原计划取消|会议取消|已取消|取消举办|暂停举行|延期另行通知|日期待定).*"))
            throw new IllegalArgumentException("通知包含取消或时间待定，已停止导入。请核对后手动修改原行程。");
        String timeHint=literal(hints,"time",text),dateHint=literal(hints,"date",text);
        String placeHint=literal(hints,"place",text),nameHint=literal(hints,"name",text);
        if(!change) {
            var event=EVENT.matcher(text);
            if(!nameHint.isBlank() && nameHint.length()<=28 && !nameHint.contains("省略"))
                put(out,"name",nameHint,nameHint,true);
            else if(event.find())put(out,"name",event.group(),event.group(),false);
        }
        boolean placeUnchanged=text.matches("(?s).*(地点|位置|地址|会场)(保持)?(不变|照旧|不调整).*");
        String site=recognizedSite(text);
        if(change && site.matches(".*(?:原定|原来|之前|原址).*") && placeHint.isBlank())site="";
        if(!placeUnchanged) {
            boolean fromModel=!placeHint.isEmpty() && !placeHint.matches(".*(不变|原地点|照旧|通知|提前|分钟|[0-9]:|更改前).*")
                && (site.isEmpty() || site.contains(placeHint) || placeHint.contains(site)
                      || text.indexOf(placeHint)>text.indexOf(site) && replacement(text,text.indexOf(placeHint)));
            String location=fromModel?cleanPlace(placeHint):site;
            if(!location.isBlank()) {
                String evidence=fromModel?placeHint:site;
                if(text.contains(location) && location.length()<=64) {
                    if(location.startsWith("南京市") && location.length()>3)location=location.substring(3);
                    put(out,"place",location,evidence,fromModel);
                    if(text.contains("附近"))warnings.add("原文提到“附近”，请将活动地点核对到具体站点。");
                }
            } else if(!change)warnings.add("缺少明确活动地点，请手动选择。");
        }
        if(text.contains("预留") && (text.contains("小时") || text.contains("分钟")))
            warnings.add("预留时长不一定等于活动时长，请确认活动结束时间。");
        String leadHint=literal(hints,"lead",text),lengthHint=literal(hints,"duration",text),shiftHint=literal(hints,"shift",text);
        var lengths=parts(LENGTH,text,m->duration(m.group(1)));
        if(!lengths.isEmpty()) {
            var p=lengths.getLast(); put(out,"duration",p.value.toString(),p.raw,!lengthHint.isBlank()&&p.raw.contains(lengthHint));
        } else if(!lengthHint.isBlank()) {
            var found=Pattern.compile(SPAN).matcher(lengthHint);
            if(found.find() && !lengthHint.contains("提前"))put(out,"duration",""+duration(found.group()),lengthHint,true);
        }
        int shift=0;
        String shiftRaw="";
        var leadChange=LEAD_EDIT.matcher(text);
        int startLead=-1,endLead=-1;
        if(leadChange.find()) {
            startLead=leadChange.start();endLead=leadChange.end();
            put(out,"advance",String.valueOf(duration(leadChange.group(1))),leadChange.group(),false);
            if(leadChange.find())throw new IllegalArgumentException("有多处不同的签到要求，请分别核对。");
        }
        for(var m=SHIFT.matcher(text);m.find();) {
            if(m.start()>=startLead && m.end()<=endLead)continue;
            int minutes=duration(m.group(2));
            String phrase=m.group(),prefix=before(text,m.start()),suffix=after(text,m.end());
            boolean early=m.group(1).matches("提前|提早|早到|前移|往前挪");
            boolean signup=early && (m.group(1).equals("早到") || suffix.matches("^(?:前来|完成|抵达|到|办理|签到|报到|入场|候场|检录|集合).*")
                || prefix.matches(".*(?:签到|要求|请|需要|至少|务必|报到|到场|须|需)$"));
            boolean isLead=early && (signup || !change);
            if(isLead) {
                put(out,"advance",""+minutes,phrase,!leadHint.isEmpty()&&leadHint.contains(phrase));
            } else if(change) {
                if(shift!=0)throw new IllegalArgumentException("通知中有多次改期，请仅提供最后一条变更。");
                shift=early?-minutes:minutes;shiftRaw=phrase;
            }
        }
        var cancelLead=Pattern.compile("无需提前|取消提前签到|不必提前").matcher(text);
        if(cancelLead.find())put(out,"advance","0",cancelLead.group(),false);
        var dates=parts(DATE,text,m->date(m,today,reference)).stream()
                .filter(d->!publication(text,d.start)).toList();
        var times=parts(TIME,text,DocumentImport::time).stream()
                .filter(t->!publication(text,t.start)).toList();
        var day=select(dates,dateHint,text,change);
        var clock=select(times,timeHint,text,change);
        Part<LocalTime> checkIn=null;
        if(times.size()>1) {
            var starts=times.stream().filter(t->after(text,t.end).matches("^(?:面试|会议|活动|考试|笔试)?(?:正式)?(?:开始|开场|召开).*")
                    || before(text,t.start).matches(".*(?:面试|会议|活动|考试|笔试)(?:时间)?[为于:]?$")).toList();
            var checkIns=times.stream().filter(t->after(text,t.end).matches("^(?:之前|前)?(?:完成|到场)?(?:签到|报到|检录|入场).*")
                    || before(text,t.start).matches(".*(?:签到|报到|检录)(?:截止|时间)?[为于:]?$")).toList();
            if(starts.size()==1 && !times.stream().anyMatch(t->replacement(text,t.start)))clock=starts.getFirst();
            if(checkIns.size()==1) {
                checkIn=checkIns.getFirst();
                if(times.size()==2 && (clock==null || clock==checkIn))clock=times.get(checkIn==times.getFirst()?1:0);
            }
            if(times.size()==2 && text.substring(times.getFirst().end,times.getLast().start).matches("(?:至|到|[-~—–])")){
                clock=times.getFirst();
                long minutes=Duration.between(clock.value,times.getLast().value).toMinutes();
                if(minutes>0 && !out.containsKey("duration"))
                    put(out,"duration",String.valueOf(minutes),text.substring(clock.start,times.getLast().end),false);
                else if(minutes<=0)warnings.add("时间段可能跨日，请手动确认时长。");
            }
        }
        if(dates.size()>1 && day==null && clock!=null) {
            for(var possible:dates)if(possible.end<=clock.start)day=possible;
        }
        LocalDateTime actual=null;
        String proof="";
        boolean modelTime=false;
        boolean unchanged=text.matches("(?s).*(?:时间|日期及时间)(?:保持)?(?:不变|照旧).*");
        if(!unchanged && clock!=null && (dates.isEmpty() || day!=null)) {
            LocalDate when=day==null?reference:day.value;
            actual=when.atTime(clock.value);
            proof=(day==null?"":day.raw+" ")+clock.raw;
            modelTime=!timeHint.isEmpty() && (clock.raw.contains(timeHint)||timeHint.contains(clock.raw));
            if(day==null && !change)warnings.add("通知没有日期，暂用车票日期或今天，请核对。");
            if(shift!=0)warnings.add("同时出现绝对时刻和相对变更，草稿采用明确时刻，请核对。");
        } else if(!unchanged && change && shift!=0 && clock==null
                && (times.isEmpty() || times.size()==1 && times.getFirst().value.equals(original.at().toLocalTime()))) {
            actual=original.at().plusMinutes(shift);
            proof=shiftRaw;modelTime=!shiftHint.isBlank() && shiftHint.contains(shiftRaw);
        } else if(!unchanged && change && day!=null && times.isEmpty()) {
            actual=day.value.atTime(original.at().toLocalTime());proof=day.raw;
        } else if(!change || !times.isEmpty() && !unchanged)
            warnings.add("活动时间不明确，请核对开始时间，勿与签到或结束时间混淆。");
        if(actual!=null) {
            put(out,"at",actual.format(MINUTE),proof,modelTime);
            if(checkIn!=null && checkIn!=clock) {
                long early=Duration.between(checkIn.value,actual.toLocalTime()).toMinutes();
                if(early>=0 && early<=720) {
                    if(out.containsKey("advance") && !out.get("advance").value().equals(String.valueOf(early)))
                        warnings.add("签到时刻与提前量不同，请核对。草稿采用明确的签到时间。");
                    put(out,"advance",String.valueOf(early),checkIn.raw+" 签到 · "+actual.toLocalTime()+" 开始",false);
                } else warnings.add("签到时刻与开始时刻可能冲突，请核对。");
            }
        }
        if(times.size()>1 || dates.size()>1)warnings.add("发现多个日期或时刻，请确认变更后生效的时间。");
        if(change) {
            Map<String,String> old=new HashMap<>();
            old.put("at",original.at().format(MINUTE));old.put("place",original.place());
            old.put("duration",String.valueOf(original.duration()));old.put("advance",String.valueOf(original.advance()));
            out.entrySet().removeIf(e->Objects.equals(old.get(e.getKey()),e.getValue().value));
        }
    }
}
