package lists

import "net/http"

type Handler struct {
	svc *Service
}

func NewHandler(svc *Service) *Handler {
	return &Handler{svc: svc}
}

// RegisterRoutes registers the feature's /api/v1 routes on mux.
func (h *Handler) RegisterRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/v1/video/watchlist", h.getWatchlist)
	mux.HandleFunc("GET /api/v1/video/watchlist/match-users", h.getWatchlistMatchUsers)
	mux.HandleFunc("POST /api/v1/video/watchlist", h.postWatchlist)
	mux.HandleFunc("DELETE /api/v1/video/watchlist/{target_type}/{target_id}", h.deleteWatchlist)
	mux.HandleFunc("GET /api/v1/video/lists", h.getLists)
	mux.HandleFunc("GET /api/v1/video/favorites", h.getFavorites)
	mux.HandleFunc("POST /api/v1/video/favorites", h.postFavorite)
	mux.HandleFunc("DELETE /api/v1/video/favorites/{target_type}/{target_id}", h.deleteFavorite)
	mux.HandleFunc("GET /api/v1/video/dropped", h.getDropped)
	mux.HandleFunc("GET /api/v1/video/custom-lists", h.getCustomLists)
	mux.HandleFunc("POST /api/v1/video/custom-lists", h.postCustomList)
	mux.HandleFunc("GET /api/v1/video/custom-lists/{id}", h.getCustomList)
	mux.HandleFunc("PUT /api/v1/video/custom-lists/{id}", h.putCustomList)
	mux.HandleFunc("DELETE /api/v1/video/custom-lists/{id}", h.deleteCustomList)
	mux.HandleFunc("GET /api/v1/video/custom-lists/{id}/items", h.getCustomListItems)
	mux.HandleFunc("POST /api/v1/video/custom-lists/{id}/items", h.postCustomListItem)
	mux.HandleFunc("DELETE /api/v1/video/custom-lists/{id}/items/{target_type}/{target_id}", h.deleteCustomListItem)
	mux.HandleFunc("PUT /api/v1/video/custom-lists/{id}/order", h.putCustomListOrder)
}
