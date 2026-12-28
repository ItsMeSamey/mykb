#pragma once
#include <QtWidgets>
#include <smallthingz/system_palette.hpp>
#include <smallthingz/widgets.hpp>

inline QPalette neutral(QPalette input,int mode=0) {
    QPalette out=input;
    for(auto group:{QPalette::Active,QPalette::Inactive,QPalette::Disabled}) {
        const bool dark=input.color(group,QPalette::Window).lightnessF()<input.color(group,QPalette::WindowText).lightnessF();
        const bool invert=mode && (mode==2)!=dark;
        for(int r=0;r<QPalette::NColorRoles;++r) {
            if(r==QPalette::NoRole) continue;
            auto role=QPalette::ColorRole(r);
            auto c=input.color(group,role);
            auto y=qGray(c.rgb());
            if(invert) y=qRound((1.0-QColor(y,y,y).redF())*255);
            out.setColor(group,role,QColor(y,y,y,c.alpha()));
        }
        auto ink=out.color(group,QPalette::WindowText),paper=out.color(group,QPalette::Window);
        out.setColor(group,QPalette::Highlight,ink);
        out.setColor(group,QPalette::HighlightedText,paper);
        out.setColor(group,QPalette::Link,ink);
        out.setColor(group,QPalette::PlaceholderText,smallthingz::SystemPalette::mix(ink,paper,.33));
#if QT_VERSION >= QT_VERSION_CHECK(6,6,0)
        out.setColor(group,QPalette::Accent,ink);
#endif
    }
    return out;
}
inline QPixmap logo(const QPalette &palette) {
    QPixmap pix(256,256);
    pix.fill(Qt::transparent);
    QPainter p(&pix);
    p.setRenderHint(QPainter::Antialiasing);
    p.scale(256./108,256./108);
    p.setPen(Qt::NoPen);
    p.setBrush(palette.windowText());
    p.drawRoundedRect(0,0,108,108,20,20);
    p.translate(54,54);p.scale(1.28,1.28);p.translate(-54,-54);
    p.setBrush(palette.window());
    p.drawRoundedRect(24,37,60,38,8,8);
    for(int i=0;i<3;i++) p.drawRect(37+13*i,28,8,4);
    p.setBrush(palette.windowText());
    for(int i=0;i<5;i++) p.drawRect(31+10*i,44,6,6);
    for(int i=0;i<4;i++) p.drawRect(36+10*i,53,6,6);
    p.drawRect(41,63,26,5);
    return pix;
}
inline QString flatStyle() {
    return R"(
        QWidget { font-size: 14px; }
        QToolButton {border:0;background:transparent;padding:4px}
        QToolButton:hover,QToolButton:checked {background:palette(mid)}
        QLabel#section {font-size:18px;font-weight:600}
        QLabel#note {color:palette(placeholder-text)}
        QPlainTextEdit,QListWidget {border:1px solid palette(mid);padding:10px;background:palette(base);color:palette(text)}
        QPlainTextEdit {font-size:18px}
        QListWidget::item {padding:8px;border-bottom:1px solid palette(midlight)}
        QListWidget::item:selected {background:palette(highlight);color:palette(highlighted-text)}
        QPushButton,QComboBox {border:1px solid palette(mid);background:palette(button);color:palette(button-text);padding:7px 13px;border-radius:3px}
        QPushButton:hover {border-color:palette(text)}
        QPushButton:disabled {color:palette(placeholder-text)}
        QPushButton:pressed,QPushButton:checked,QPushButton#primary {background:palette(highlight);color:palette(highlighted-text);border-color:palette(highlight)}
    )";
}
