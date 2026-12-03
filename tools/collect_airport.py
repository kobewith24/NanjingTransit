import bs4,subprocess
def soup(url):
 return bs4.BeautifulSoup(subprocess.check_output(['curl.exe','--max-time','20','-Ls',url]),'html.parser')
import concurrent.futures,json,pathlib,re

base='https://www.modiauto.com.cn'

pairs=[(i,base+'/cx/bus_'+str(i)+'.html') for i in [140090,123511,136639,138916,86841,121957,94180,114998,114997,36193,57367]]
def get(p):
 name,url=p
 s=soup(url)
 raw=s.get_text(' ',strip=True)
 times=re.findall(r'\d\d:\d\d',raw.split('发车时刻：')[-1].split('开往方向')[0]) if '发车时刻：' in raw else []
 stops=[tr.find_all('td')[1].text for tr in s.find_all('tr') if tr.td and tr.td.text.isdigit()]
 return dict(name=name,url=url,times=times,stops=stops,date=re.search('数据时间：([0-9-]+)',raw)[1])
x=list(concurrent.futures.ThreadPoolExecutor(2).map(get,pairs))
pathlib.Path('.cache/sources/airport.json').write_text(json.dumps(x,ensure_ascii=False),encoding='utf8')
for p in x:print(len(p['times']),p['stops'])
