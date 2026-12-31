#pragma once
#include <QFontInfo>
#include <QPainter>

// Both the Wayland strip and Qt editor paint a copy. Selection and
// accessibility retain the full candidate. The caller owns painter state.
inline QString fitSuggestion(QPainter &painter,const QString &word,int width) {
    if(width<=0)return {};
    const int advance=painter.fontMetrics().horizontalAdvance(word);
    if(advance<=width)return word;
    auto font=painter.font();
    const int px=QFontInfo(font).pixelSize();
    if(px>12){
        font.setPixelSize(qMax(12,px*width/advance));
        painter.setFont(font);
    }
    return painter.fontMetrics().elidedText(word,Qt::ElideMiddle,width);
}
