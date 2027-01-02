// Independent compact CTC prefix decoder for public MyKB model research.
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <limits>
#include <memory>
#include <stdexcept>
#include <string_view>
#include <vector>
namespace {
constexpr uint32_t none=UINT32_MAX;
struct Node {
 uint32_t child=none,sibling=none,terminal=none;
 uint8_t letter=0;
 float descendantPrior=-std::numeric_limits<float>::infinity();
};
struct Alias{uint32_t id,next=none;};
struct State{float blank=0,text=0;};
struct Candidate{uint32_t node;float score;};
struct Out{uint32_t id;float logScore;};
struct BeamRow{uint32_t id;float blank,text;};
class Trie {
 std::vector<Node> nodes{Node{}};
 std::vector<Alias> aliases;
 std::vector<float> priors;
 std::vector<State> scratch;
 std::vector<uint32_t> stamps;
 std::vector<Candidate> next;
 std::vector<BeamRow> current;
 std::vector<Out> result;
 std::vector<uint32_t> touched;
 uint32_t stamp=0;
 uint32_t child(uint32_t parent,uint8_t letter){
  for(uint32_t i=nodes[parent].child;i!=none;i=nodes[i].sibling)if(nodes[i].letter==letter)return i;
  uint32_t id=nodes.size();
  Node n;n.sibling=nodes[parent].child;n.letter=letter;nodes.push_back(n);nodes[parent].child=id;
  return id;
 }
 void add(uint32_t id,float b,float p){
  if(stamps[id]!=stamp){stamps[id]=stamp;scratch[id]={};touched.push_back(id);}
  scratch[id].blank+=b;scratch[id].text+=p;
 }
 static bool better(Candidate a,Candidate b){return a.score>b.score || (a.score==b.score && a.node<b.node);}
public:
 Trie(const char* const* words,const float* prior,uint32_t count):priors(prior,prior+count){
  for(uint32_t i=0;i<count;i++){
   uint32_t id=0;float p=prior[i];if(!std::isfinite(p))throw std::invalid_argument("nonfinite prior");
   nodes[0].descendantPrior=std::max(nodes[0].descendantPrior,p);
   for(char c:std::string_view(words[i])){
    if(c=='\'')continue;
    if(c<'a'||c>'z')throw std::invalid_argument("bad word");
    id=child(id,uint8_t(c-'a'+1));nodes[id].descendantPrior=std::max(nodes[id].descendantPrior,p);
   }
   if(!id)throw std::invalid_argument("empty physical word");
   uint32_t alias=aliases.size();aliases.push_back({i,nodes[id].terminal});nodes[id].terminal=alias;
  }
  nodes.shrink_to_fit();aliases.shrink_to_fit();scratch.resize(nodes.size());stamps.resize(nodes.size());touched.reserve(8192);current.reserve(512);next.reserve(8192);result.reserve(1024);
 }
 uint32_t size()const{return nodes.size();}
 uint64_t bytes()const{return nodes.capacity()*sizeof(Node)+aliases.capacity()*sizeof(Alias)+priors.capacity()*sizeof(float)+scratch.capacity()*sizeof(State)+stamps.capacity()*sizeof(uint32_t)+current.capacity()*sizeof(BeamRow)+next.capacity()*sizeof(Candidate)+touched.capacity()*sizeof(uint32_t)+result.capacity()*sizeof(Out);}
 uint32_t decode(const float* p,uint32_t frames,uint32_t width,float weight,float lookahead,uint32_t k,uint32_t* ids,float* scores){
  if(!p||!frames||!width||width>4096||!k||k>4096||!std::isfinite(weight)||!std::isfinite(lookahead))return 0;
  current.clear();current.reserve(width);current.push_back({0,1,0});
  next.clear();
  for(uint32_t t=0;t<frames;t++){
   const float* row=p+t*27;
   for(int c=0;c<27;c++)if(!std::isfinite(row[c])||row[c]<0)return 0;
   if(++stamp==0){std::fill(stamps.begin(),stamps.end(),0);stamp=1;}
   touched.clear();next.clear();
   for(auto h:current){
    const auto& n=nodes[h.id];const float total=h.blank+h.text;
    if(total<=0)continue;
    add(h.id,total*row[0],n.letter?h.text*row[n.letter]:0);
    for(uint32_t child=n.child;child!=none;child=nodes[child].sibling){
     const auto c=nodes[child].letter;
     const float value=(c==n.letter?h.blank:total)*row[c];
     if(value>0)add(child,0,value);
    }
   }
   float peak=0;
   for(uint32_t id:touched){const auto x=scratch[id];peak=std::max(peak,x.blank+x.text);}
   if(!(peak>0))return 0;
   for(uint32_t id:touched){
    const auto s=scratch[id];const float sum=s.blank+s.text;
    if(sum<=0)continue;
    // Normalize probabilities per frame. Relative CTC scores are exact
    // apart from ordinary floating precision; a lexicon prior only
    // affects beam selection, never the acoustic sum.
    float score=lookahead==0.f?sum:std::log(sum/peak)+lookahead*nodes[id].descendantPrior;
    next.push_back({id,score});
   }
   if(next.size()>width){std::nth_element(next.begin(),next.begin()+width,next.end(),better);next.resize(width);}
   current.clear();
   // One common normalizer cancels from all candidates.
   for(auto x:next){auto s=scratch[x.node];current.push_back({x.node,s.blank/peak,s.text/peak});}
  }
  result.clear();
  for(auto h:current){
   if(h.blank+h.text<=0)continue;
   const float logp=std::log(h.blank+h.text);
   for(uint32_t a=nodes[h.id].terminal;a!=none;a=aliases[a].next){
    const auto id=aliases[a].id;result.push_back({id,logp+weight*priors[id]});
   }
  }
  auto cmp=[](Out a,Out b){return a.logScore>b.logScore || (a.logScore==b.logScore && a.id<b.id);};
  if(result.size()>k){std::nth_element(result.begin(),result.begin()+k,result.end(),cmp);result.resize(k);}
  std::sort(result.begin(),result.end(),cmp);
  for(uint32_t i=0;i<result.size();i++){ids[i]=result[i].id;scores[i]=result[i].logScore;}
  return result.size();
 }
};

// Exact CTC probability of one spelling, independent of beam pruning.
// A 64-character maximum requires at most 129 alternating blank/letter states.
float exactWord(const float* probs,uint32_t frames,std::string_view word){
 std::array<uint8_t,129> label{};uint32_t n=1,minimum=0;uint8_t previous=0;
 for(char c:word){
  if(c=='\'')continue;
  if(c<'a'||c>'z'||n+2>label.size())return -std::numeric_limits<float>::infinity();
  uint8_t a=c-'a'+1;label[n]=a;n+=2;minimum+=1+(a==previous);previous=a;
 }
 if(n==1||minimum>frames)return -std::numeric_limits<float>::infinity();
 std::array<double,129> row{},next{};row[0]=1.;double logscale=0.;
 for(uint32_t t=0;t<frames;t++){
  const float* p=probs+size_t(t)*27;double peak=0.;
  for(uint32_t i=0;i<n;i++){
   double a=row[i]+(i?row[i-1]:0.);
   if(i>=2&&label[i]&&label[i]!=label[i-2])a+=row[i-2];
   next[i]=a*double(p[label[i]]);
   peak=std::max(peak,next[i]);
  }
  if(!(peak>0.))return -std::numeric_limits<float>::infinity();
  if(peak<1e-100){logscale+=std::log(peak);for(uint32_t i=0;i<n;i++)next[i]/=peak;}
  row.swap(next);
 }
 double value=row[n-1]+row[n-2];
 return value>0. ? float(std::log(value)+logscale):-std::numeric_limits<float>::infinity();
}

}
extern "C" {
void ctc_exact_words(const float* p,uint32_t frames,const char* const* words,uint32_t n,float* scores){
 for(uint32_t i=0;i<n;i++)scores[i]=exactWord(p,frames,words[i]);
}
void* ctc_create(const char* const* words,const float* priors,uint32_t n){try{return new Trie(words,priors,n);}catch(...){return nullptr;}}
void ctc_free(void* ptr){delete static_cast<Trie*>(ptr);}
uint32_t ctc_nodes(void* ptr){return static_cast<Trie*>(ptr)->size();}
uint64_t ctc_bytes(void* ptr){return static_cast<Trie*>(ptr)->bytes();}
uint32_t ctc_decode(void* ptr,const float* p,uint32_t frames,uint32_t width,float w,float l,uint32_t k,uint32_t* ids,float* scores){try{return static_cast<Trie*>(ptr)->decode(p,frames,width,w,l,k,ids,scores);}catch(...){return 0;}}
}
