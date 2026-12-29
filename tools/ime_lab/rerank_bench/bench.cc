#include "t9_rerank_model.h"
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <algorithm>
#include <unordered_map>
using namespace cyime; using C=std::chrono::steady_clock;
double own_mb(){ // memory of our own (the file it was read from does not count)
  std::ifstream f("/proc/self/statm"); double all=0,here=0,shared=0; f>>all>>here>>shared; return (here-shared)*4096/1048576; }
double ms(C::time_point a){return std::chrono::duration<double,std::milli>(C::now()-a).count();}
int main(int c,char**v){ // model vocab groups [p]; HALF=1: half a byte a weight
  std::unordered_map<std::string,int> V; {std::ifstream f(v[2]);std::string l;int i=0;while(std::getline(f,l))V.emplace(l,i++);}
  auto a=C::now(); auto m=T9RerankModel::Load(v[1], std::getenv("HALF") != nullptr); if(!m){puts("no load");return 1;} fprintf(stderr,"load %.0f ms, kept %.1f MB\n",ms(a),own_mb());
  auto tok=[&](const std::string&s){std::vector<int32_t>o;for(size_t i=0;i<s.size();){unsigned char b=s[i];size_t n=b<0x80?1:b<0xE0?2:b<0xF0?3:4;auto t=V.find(s.substr(i,n));o.push_back(t==V.end()?3:t->second);i+=n;}return o;};
  std::vector<std::vector<std::string>> g(1); std::string l; std::ifstream f(v[3]);
  while(std::getline(f,l)) if(l.empty()) g.emplace_back(); else g.back().push_back(l);
  std::vector<double> t; size_t st=0; for(int rep=0;rep<(c>4?1:3);++rep)for(auto&x:g){ if(x.empty())continue; m->Forget(); auto a=C::now(); std::vector<std::vector<int32_t>> k; for(auto&s:x)k.push_back(tok(s)); auto r=m->Score({},k);
    t.push_back(ms(a)); st+=m->last_read(); if(c>4) for(size_t i=0;i<r.size();++i) printf("%.6f\t%s\n",r[i],x[i].c_str());}
  std::sort(t.begin(),t.end()); fprintf(stderr,"%zu groups median %.1f p95 %.1f ms, read/group %.1f\n",t.size(),t[t.size()/2],t[t.size()*95/100],double(st)/t.size()); }
