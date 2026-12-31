#pragma once
// Included only in an explicitly built private provider qualification.
// Native product C inference is not enabled on the Qt event loop. Before
// activation the latency-sensitive provider needs an async original-owner
// dispatch gate, separately qualified with real compositor/ARM/V1 quality.
#ifdef MYKB_FROZEN_QUALIFICATION
#include "frozen_c_qt.h"
#include "glide.h"
#include <limits>
#include <optional>
class FrozenProviderQualification {
public:
 enum class Phase { Preview,Final,Typed };
 struct Receipt { QString modelId;quint64 editor;Phase phase;keyboardModels::frozen::Head head;keyboardModels::frozen::Result raw; };
 using Observer=std::function<void(const Receipt&)>;
 struct Evidence {QString modelId;quint64 ownerGeneration,ticket;keyboardModels::frozen::Head head;uint32_t chosen;QList<uint32_t> offered;};
private:
 std::unique_ptr<keyboardModels::frozen::Candidate> candidate_;
 Observer observer_;
 quint64 serial_=0;
 quint64 editor_=0;
 std::optional<Receipt> lastFinal_;
public:
 FrozenProviderQualification(std::unique_ptr<keyboardModels::frozen::Candidate> candidate,Observer observer):
    candidate_(std::move(candidate)),observer_(std::move(observer)){Q_ASSERT(candidate_&&observer_);}
 void retireEditor(quint64 editor){
    if(serial_)candidate_->cancel(serial_);
    editor_=editor;lastFinal_.reset();
 }
 std::optional<Receipt> run(quint64 editor,Phase phase,keyboardModels::frozen::Head head,
      const QString& prefix,const std::array<QString,3>& history,const std::array<float,65>* trace=nullptr){
    if(editor_!=editor)retireEditor(editor);
    if(serial_==std::numeric_limits<quint64>::max())return {};
    auto ticket=++serial_;lastFinal_.reset();
    auto value=candidate_->query(ticket,head,prefix,history,trace);
    if(!value||value->ticket!=ticket||editor_!=editor)return {};
    Receipt r{QStringLiteral("cpack2-0cbf2175cb3188cda724b610317d0ad7fbda8243451d4df54d5f518821ecf064"),editor,phase,head,*value};
    if(phase==Phase::Final&&r.raw.supported)lastFinal_=r;
    observer_(r);return r;
 }
 QString gesture(quint64 editor,const Trace& path,bool final){
    if(path.size()<2)return {};
    const auto trace=resample(path);
    const auto raw=run(editor,final?Phase::Final:Phase::Preview,keyboardModels::frozen::Head::Gesture,{}, {},&trace);
    // Private UI preview displays only raw candidate text; final is
    // observed, never committed and never converted into a V1 Gesture.
    if(final||!raw||!raw->raw.supported||raw->raw.hits.isEmpty())return {};
    return raw->raw.hits.first().word;
 }
 void typed(quint64 editor,const QString& text){
    const auto rawPrefix=prefixOf(text);const auto prefix=rawPrefix.toLower();
    auto words=contextOf(text.chopped(rawPrefix.size()).toLower());
    std::array<QString,3> history{};for(int i=0;i<qMin(3,int(words.size()));++i)history[3-qMin(3,int(words.size()))+i]=words[words.size()-qMin(3,int(words.size()))+i];
    using H=keyboardModels::frozen::Head;
    if(prefix.isEmpty())run(editor,Phase::Typed,H::Context,{},history);
    else{run(editor,Phase::Typed,H::Prefix,prefix,history);run(editor,Phase::Typed,H::Correction,prefix,history);}
 }
 // Fixture-only generation-specific choice evidence, memory only. The
 // observer cannot supply its own logits or vector. No archive/batches API.
 std::optional<Evidence> evidence(quint64 editor,quint64 ticket,uint32_t chosen){
    if(!lastFinal_||lastFinal_->editor!=editor||lastFinal_->raw.ticket!=ticket||editor_!=editor)return {};
    QList<uint32_t> ids;for(const auto& h:lastFinal_->raw.hits)ids.append(h.id);
    if(!ids.contains(chosen))return {};
    Evidence receipt{lastFinal_->modelId,lastFinal_->raw.generation,ticket,lastFinal_->head,chosen,std::move(ids)};lastFinal_.reset();return receipt;
 }
};
// Private harness only, compiled without this symbol in release.
void mykbAttachFrozenQualificationForFixture(std::unique_ptr<FrozenProviderQualification> trial);
#endif
