import random
random.seed(1); S="那这周又别想准点下班了 帮我找一个评分高的景点吧 把车型和车牌告诉我谢谢你 今天晚上我们一起去吃火锅 你好我想预订一家便宜的酒店 这家餐馆的人均消费是多少 明天早上记得叫我起床哦".split()
V="的一是在不了有和人这中大为上个国我以要他时来用们生到作地于出就分对成会可主发年动同工也能下过子说产种面而方后多定行学法所民得经".strip()
with open('groups.txt','w') as f:
    for _ in range(40):
        b=random.choice(S); g=[b]
        while len(g)<24:
            x=list(random.choice(g)); 
            for _ in range(random.choice((1,1,2))): x[min(len(x)-1,int(random.triangular(0,len(x),len(x))))]=random.choice(V)
            x=''.join(x)
            if x not in g: g.append(x)
        f.write('\n'.join(g)+'\n\n')
