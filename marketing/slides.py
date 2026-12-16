from PIL import Image, ImageDraw, ImageFont
W,H=1080,1350; ORANGE=(255,122,26)
F=lambda s,b=True: ImageFont.truetype("C:/Windows/Fonts/malgunbd.ttf" if b else "C:/Windows/Fonts/malgun.ttf",s)
SLIDES=[("02_run_detail","러닝 기록","GPS로 경로·구간 페이스까지\n화면 꺼져도 계속 기록"),
        ("03_plan","자동 훈련표","다가오는 대회에 맞춰\n주간 훈련을 알아서 짜줘요"),
        ("04_race","마라톤 대회 D-day","전국 대회 일정 검색하고\n참가 대회 D-day 관리"),
        ("06_shoes","러닝화 관리","신발별 누적 거리 기록,\n교체할 때 알려드려요")]
for i,(f,title,sub) in enumerate(SLIDES,2):
    img=Image.new("RGB",(W,H),(0,0,0)); d=ImageDraw.Draw(img)
    d.text((W//2,100),f"{i} / 5",font=F(30,False),fill=(140,140,140),anchor="mm")
    d.text((W//2,190),title,font=F(84),fill=ORANGE,anchor="mm")
    d.multiline_text((W//2,320),sub,font=F(42,False),fill="white",anchor="mm",align="center",spacing=14)
    s=Image.open(f"docs/img/{f}.webp").convert("RGB"); h=880; s=s.resize((int(s.width*h/s.height),h))
    m=Image.new("L",s.size,0); ImageDraw.Draw(m).rounded_rectangle((0,0,*s.size),36,fill=255)
    img.paste(s,(W//2-s.width//2,420),m)
    img.save(f"marketing/insta_{i}.png")
