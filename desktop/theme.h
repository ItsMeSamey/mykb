#pragma once
#include <QtWidgets>
#include <smallthingz/system_palette.hpp>
#include <smallthingz/widgets.hpp>

inline QPixmap logo() {
    return QIcon("ui/qt/applications/mykb/mykb.svg").pixmap(256,256);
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
        QListWidget {font-size:12px}
        QListWidget::item {padding:8px;border-bottom:1px solid palette(midlight)}
        QListWidget::item:selected {background:palette(highlight);color:palette(highlighted-text)}
        QPushButton,QComboBox {border:1px solid palette(mid);background:palette(button);color:palette(button-text);padding:7px 13px;border-radius:3px}
        QPushButton:hover {border-color:palette(text)}
        QPushButton:disabled {color:palette(placeholder-text)}
        QPushButton:pressed,QPushButton:checked,QPushButton#primary {background:palette(highlight);color:palette(highlighted-text);border-color:palette(highlight)}
    )";
}
