import bs4,subprocess
def soup(url):
 return bs4.BeautifulSoup(subprocess.check_output(['curl.exe','--max-time','20','-Ls',url]),'html.parser')
import concurrent.futures,json,pathlib,re

def read(i):
 url='https://www.modiauto.com.cn/cx/bus_s'+str(i)+'.html'
 try:
  s=soup(url)
  date=re.search(r'数据时间\D*(20\d\d-\d\d-\d\d)',s.get_text(' ',strip=True))
  return [s.title.get_text(),date.group(1) if date else '',url,[[tr.td.text,tr.find_all('td')[1].text] for tr in s.find_all('tr') if tr.td and len(tr.find_all('td'))==2 and tr.a]]
 except Exception:return None
rows=list(filter(None,concurrent.futures.ThreadPoolExecutor(3).map(read,[484078,23105,34668,34669,47023,55739,83134,103210,122142,122148,158643,164268,175358,215767,224402,227011,247175,247178,250778,261111,267150,346469,427103,437400,534145,577137,585402,666087,717472,757165,790222,815170,859588,917008,942409,994509,1002269,1041870,1045929,1058829,1083087,1158300,1261728,2195247,2206737,2971919])))
pathlib.Path('.cache/sources/hubs.json').write_text(json.dumps(rows,ensure_ascii=False),encoding='utf8')
print(len(rows),sum(len(x[3]) for x in rows),str(rows[0])[:180])
