#pragma once
#include <QtCore>
#include <cmath>
#include "federation.h"

inline const QStringList qwerty={"qwertyuiop","asdfghjkl","zxcvbnm"};
inline QPointF keyPoint(QChar c) {
    for(int i=0;i<3;i++) {
        auto j=qwerty[i].indexOf(c);
        if(j>=0) return {j+(10-qwerty[i].size())*.5,double(i)};
    }
    return {-1,-1};
}
struct Correction { QString word; double score=0; };
